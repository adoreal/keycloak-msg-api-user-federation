package dk.rmgroup.keycloak.storage.api.msg;

import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.LINK;
import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.mail;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.json.JSONObject;
import org.junit.Test;
import org.keycloak.storage.user.SynchronizationResult;

/** What a sync does with the answer of Microsoft Graph, from the HTTP reply to the users of the realm. */
public class GraphAnswerTest {

  private final FakeRealm realm = new FakeRealm();
  /** The rows for each path. A path with no rows gives an error 500. */
  private final Map<String, List<JSONObject>> graph = new HashMap<>();
  private final List<String> userQueries = new CopyOnWriteArrayList<>();

  public GraphAnswerTest() {
    realm.config.put("groupMap", "{\"Staff\": \"/staff\"}");
    realm.user("ann", true, LINK);
    realm.users.get("ann").put("Groups", Set.of("staff"));
    graph.put("/v1.0/groups", List.of(new JSONObject(Map.of("id", "g1", "displayName", "Staff"))));
    graph.put("/v1.0/groups/g1/transitiveMembers", List.of(row("ann")));
    graph.put("/v1.0/users", List.of(row("ann")));
  }

  private static JSONObject row(String name) {
    return new JSONObject(Map.of("@odata.type", "#microsoft.graph.user", "id", "id-" + name, "userPrincipalName",
        mail(name), "mail", mail(name), "givenName", name, "surname", "Test", "accountEnabled", true));
  }

  private SynchronizationResult sync() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      List<JSONObject> rows = graph.get(exchange.getRequestURI().getPath());
      if (exchange.getRequestURI().getQuery().contains("userPrincipalName")) {
        userQueries.add(exchange.getRequestURI().getQuery());
      }
      byte[] body = new JSONObject().put("value", rows == null ? List.of() : rows).toString().getBytes();
      exchange.sendResponseHeaders(rows == null ? 500 : 200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    try {
      return realm.provider.runSync(realm.sessions, "realm", realm.config,
          (token, groups) -> MsgApiUserStorageProviderFactory.getMsgApiUsers(
              "http://127.0.0.1:" + server.getAddress().getPort() + "/v1.0/", "token", groups, true,
              List.of("example.com")));
    } finally {
      server.stop(0);
    }
  }

  private void assertRefused() throws Exception {
    assertEquals(1, sync().getFailed());
    realm.lastEvent("sync-error");
    assertEquals(List.of(), realm.writes);
  }

  @Test
  public void both_queries_ask_for_every_field() throws Exception {
    assertEquals(0, sync().getFailed());
    assertEquals("group members and all users", 2, userQueries.size());
    assertTrue(userQueries.toString(), userQueries.stream()
        .allMatch(q -> q.contains("$select=id,") && q.contains(",accountEnabled,userType")));
  }

  @Test
  public void all_users_row_is_newer_and_keeps_the_mapped_group() throws Exception {
    graph.put("/v1.0/users", List.of(row("ann").put("userPrincipalName", mail("smith")).put("mail", mail("smith"))));
    assertEquals(0, sync().getFailed());
    assertEquals(Set.of("ann"), realm.users.keySet());
    assertEquals(mail("smith"), realm.users.get("ann").get("Username"));
    assertEquals(Set.of("staff"), realm.users.get("ann").get("Groups"));
  }

  @Test
  public void mapped_group_that_is_not_returned_refuses_the_sync() throws Exception {
    graph.put("/v1.0/groups", List.of());
    assertRefused();
  }

  @Test
  public void group_that_the_realm_does_not_have_refuses_the_sync() throws Exception {
    realm.config.put("groupMap", "{\"Staff\": \"/staff\", \"Admins\": \"/not-in-the-realm\"}");
    realm.user("admin", true, LINK);
    assertRefused();
    realm.config.put("groupMap", "{\"Staff\": \"/staff\"}");
    realm.config.put("importUsersNotInMappedGroups", "true");
    realm.config.put("groupsForUsersNotInMappedGroups", "/not-in-the-realm");
    assertRefused();
  }

  @Test
  public void group_map_that_cannot_be_read_refuses_the_sync() throws Exception {
    realm.config.put("groupMap", "{\"Staff\": ");
    assertRefused();
  }

  @Test
  public void group_members_that_cannot_be_read_refuse_the_sync() throws Exception {
    graph.remove("/v1.0/groups/g1/transitiveMembers");
    assertRefused();
  }

  @Test
  public void missing_account_enabled_refuses_the_sync() throws Exception {
    for (Object value : new Object[] { null, JSONObject.NULL }) {
      graph.put("/v1.0/users", List.of(row("ann").put("accountEnabled", value)));
      assertRefused();
    }
  }

  @Test
  public void guests_and_other_domains_are_filtered_on_both_paths() throws Exception {
    for (String path : List.of("/v1.0/groups/g1/transitiveMembers", "/v1.0/users")) {
      graph.put(path, List.of(row("ann"), row("guest").put("userType", "Guest"),
          row("bob").put("userPrincipalName", "bob@other.test").put("mail", "bob@other.test")));
      assertEquals(0, sync().getFailed());
      assertEquals(Set.of("ann"), realm.users.keySet());
      graph.put(path, List.of(row("ann")));
    }
  }

  @Test
  public void row_without_sign_in_name_does_not_stop_the_sync() throws Exception {
    JSONObject noName = row("ann").put("userPrincipalName", JSONObject.NULL);
    noName.remove("accountEnabled");
    graph.put("/v1.0/groups/g1/transitiveMembers", List.of(noName));
    graph.put("/v1.0/users", List.of(noName, row("new")));
    SynchronizationResult result = sync();
    assertEquals(1, result.getFailed());
    assertEquals(1, result.getAdded());
    realm.lastEvent("sync-finished");
    assertTrue(realm.enabled("ann"));
  }
}
