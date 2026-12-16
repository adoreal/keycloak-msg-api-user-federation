package dk.rmgroup.keycloak.storage.api.msg;

import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.LINK;
import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.OBJECT_ID;
import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.mail;
import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.person;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.Test;
import org.keycloak.storage.user.SynchronizationResult;

/** Which user of the realm a person of the directory is, and what the sync writes to it. */
public class UserMatchingTest {

  private final FakeRealm realm = new FakeRealm();

  private void sync(int failed, MsgApiUser... answer) {
    realm.config.put("onlyUseGroupsInGroupMap", "true");
    realm.answer.clear();
    realm.answer.addAll(List.of(answer));
    assertEquals(failed, realm.sync().getFailed());
    realm.lastEvent("sync-finished");
  }

  /** [S:one-person-who-cannot-be-imported-does-not-stop-the-others] */
  @Test
  public void one_commit_failure_stands_alone() {
    realm.user("local", true, null);
    realm.user("bob", true, LINK);
    realm.answer.add(new MsgApiUser("id-ann", mail("ann"), mail("local"), "Ann", "Test", "", true));
    realm.answer.add(person("bob", false));
    SynchronizationResult result = realm.sync();
    assertEquals(1, result.getFailed());
    assertEquals(0, result.getAdded());
    assertFalse(realm.enabled("bob"));
    assertEquals(Set.of("bob", "local"), realm.users.keySet());
    realm.lastEvent("sync-finished");
  }

  @Test
  public void groups_follow_the_group_map() {
    realm.config.put("groupMap", "{\"Staff\": \"/staff\", \"Other\": \"/other\"}");
    realm.config.put("onlyUseGroupsInGroupMap", "true");
    realm.user("ann", true, LINK);
    realm.users.get("ann").put("Groups", Set.of("other", "by-hand"));
    MsgApiUser ann = person("ann", true);
    ann.addGroup("Staff");
    realm.answer.add(ann);
    assertEquals(1, realm.sync().getUpdated());
    assertEquals(Set.of("by-hand", "staff"), realm.users.get("ann").get("Groups"));
  }

  @Test
  public void unchanged_user_gets_the_id() {
    realm.user("ann", true, LINK);
    realm.users.get("ann").remove(OBJECT_ID);
    realm.answer.add(person("ann", true));
    assertEquals(1, realm.sync().getUpdated());
    assertEquals("id-ann", realm.users.get("ann").get(OBJECT_ID));
  }

  @Test
  public void unchanged_user_gets_the_link() {
    realm.user("ann", true, null);
    realm.users.get("ann").put(OBJECT_ID, "id-ann");
    realm.config.put("allowUpdateUpnDomains", "example.com");
    realm.answer.add(person("ann", true));
    assertEquals(1, realm.sync().getUpdated());
    assertEquals(LINK, realm.users.get("ann").get("FederationLink"));
  }

  @Test
  public void second_sync_writes_nothing() {
    realm.config.put("doNotOverrideMobileWithEmpty", "true");
    realm.user("ann", true, LINK);
    realm.user("gone", true, LINK);
    realm.users.get("ann").put("LastName", null);
    realm.answer.add(new MsgApiUser("id-ann", mail("ann"), mail("ann"), "Ann", "", "", true));
    realm.answer.add(person("new", true));
    assertEquals(0, realm.sync().getFailed());
    realm.writes.clear();
    SynchronizationResult second = realm.sync();
    assertEquals(List.of(), realm.writes);
    assertEquals(0, second.getAdded() + second.getUpdated() + second.getFailed());
  }

  /** The disabled user that nobody claims keeps no id, the other one gets it in this sync. */
  @Test
  public void finished_event_counts_linked_users_without_id() {
    for (String name : List.of("ann", "old")) {
      realm.user(name, name.equals("ann"), LINK);
      realm.users.get(name).remove(OBJECT_ID);
    }
    realm.user("local", true, null);
    realm.answer.add(person("ann", true));
    realm.sync();
    String event = realm.lastEvent("sync-finished");
    assertTrue(event, event.contains("\"linkedUsersWithoutObjectId\":1"));
  }

  @Test
  public void graph_queries_ask_for_the_id() throws Exception {
    List<String> queries = new CopyOnWriteArrayList<>();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      queries.add(exchange.getRequestURI().getQuery());
      byte[] body = ("{\"value\": [{\"@odata.type\": \"#microsoft.graph.user\", \"id\": \"id-ann\","
          + "\"userPrincipalName\": \"ann" + queries.size() + "\", \"mail\": \"ann@example.com\"}]}").getBytes();
      exchange.sendResponseHeaders(200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    try {
      MsgApiUserStorageProviderFactory.GroupMapConfig groups = realm.provider.new GroupMapConfig();
      groups.getGroupMap().put("00000000-0000-0000-0000-000000000001", FakeRealm.group("staff"));
      List<MsgApiUser> people = MsgApiUserStorageProviderFactory.getMsgApiUsers(
          "http://127.0.0.1:" + server.getAddress().getPort() + "/v1.0/", "token", groups, true, List.of());
      assertEquals(List.of("id-ann", "id-ann"), people.stream().map(MsgApiUser::getId).toList());
      assertEquals("group members and all users", 2, queries.size());
      assertTrue(queries.toString(), queries.stream()
          .allMatch(q -> q.contains("$select=id,") && q.contains(",accountEnabled,userType")));
    } finally {
      server.stop(0);
    }
  }

  @Test
  public void disable_survives_a_failed_rename_commit() {
    realm.user("ann", true, LINK);
    realm.user("bob", true, null);
    realm.users.get("bob").put("Username", "bob");
    sync(1, person("id-ann", "ann", "bob", false));
    assertFalse(realm.enabled("ann"));
    assertEquals("the failed transaction leaves nothing", mail("ann"), realm.users.get("ann").get("Username"));
  }

  @Test
  public void import_uses_the_plan() {
    realm.user("ann", true, LINK);
    sync(0, person("id-ann", "smith", "smith", true), person("new", true));
    assertEquals("one read before the writes and one after them", 2, realm.reads.get());
  }

  @Test
  public void count_that_fails_after_the_writes_is_unknown() {
    realm.user("ann", true, LINK);
    realm.afterFirstRead = () -> realm.unreadable = true;
    sync(0, person("ann", false));
    assertFalse(realm.enabled("ann"));
    String event = realm.lastEvent("sync-finished");
    assertTrue(event, event.contains("\"linkedUsersWithoutObjectId\":\"unknown\""));
  }

  @Test
  public void user_removed_during_the_sync_is_one_failure() {
    realm.user("ann", true, LINK);
    realm.afterFirstRead = () -> realm.users.remove("ann");
    sync(1, person("ann", true));
    assertEquals(Set.of(), realm.users.keySet());
  }
}
