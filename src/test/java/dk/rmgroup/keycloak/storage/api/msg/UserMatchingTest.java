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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.Test;
import org.keycloak.storage.user.SynchronizationResult;

/** Which user of the realm a person of the directory is, and what the sync writes to it. */
public class UserMatchingTest {

  private FakeRealm realm = new FakeRealm();

  /** A linked or local user in one group, with no stored object id. */
  private void userWithoutId(String name, boolean enabled, String link) {
    realm.user(name, enabled, link);
    realm.users.get(name).remove(OBJECT_ID);
    realm.users.get(name).put("Groups", Set.of("staff"));
  }

  private void sync(int failed, MsgApiUser... answer) {
    realm.config.put("onlyUseGroupsInGroupMap", "true");
    realm.answer.clear();
    realm.answer.addAll(List.of(answer));
    assertEquals(failed, realm.sync().getFailed());
    realm.lastEvent("sync-finished");
  }

  private void assertUser(String id, String name, String objectId, boolean enabled) {
    Map<String, Object> user = realm.users.get(id);
    assertEquals(mail(name), user.get("Username"));
    assertEquals(mail(name), user.get("Email"));
    assertEquals(objectId, user.get(OBJECT_ID));
    assertEquals(enabled, user.get("Enabled"));
    assertEquals(Set.of("staff"), user.get("Groups"));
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

  /** [S:a-colleague-renamed-in-microsoft-keeps-their-user-and-access] */
  @Test
  public void rename_keeps_the_user() {
    realm.user("ann", true, LINK);
    realm.users.get("ann").put("Groups", Set.of("staff"));
    sync(0, person("id-ann", "smith", "smith", true));
    assertUser("ann", "smith", "id-ann", true);
    assertEquals(1, realm.users.size());
  }

  /** [S:a-person-synced-before-object-ids-were-stored-is-protected-at-the-next-sync] */
  @Test
  public void unchanged_user_gets_the_id_then_survives_rename() {
    userWithoutId("ann", true, LINK);
    sync(0, person("ann", true));
    assertUser("ann", "ann", "id-ann", true);
    sync(0, person("id-ann", "smith", "smith", true));
    assertUser("ann", "smith", "id-ann", true);
  }

  /** [S:an-administrator-whose-username-is-not-their-microsoft-sign-in-name-is-taken-over-by-email] */
  @Test
  public void takeover_by_email() {
    userWithoutId("ann", true, null);
    realm.config.put("allowUpdateUpnDomains", "example.com");
    sync(0, person("id-ann", "a.smith", "ann", true));
    assertUser("ann", "ann", "id-ann", true);
    assertEquals(LINK, realm.users.get("ann").get("FederationLink"));
    assertEquals(1, realm.users.size());
  }

  /** [S:a-new-colleague-with-a-reused-sign-in-name-does-not-get-the-old-user] */
  @Test
  public void other_object_id_is_refused() {
    for (MsgApiUser other : List.of(person("id-x", "ann", "x", true), person("id-x", "x", "ann", true))) {
      realm = new FakeRealm();
      realm.user("ann", true, LINK);
      realm.users.get("ann").put("Groups", Set.of("staff"));
      sync(1, other);
      assertUser("ann", "ann", "id-ann", false);
      assertEquals(List.of("ann.Enabled"), realm.writes);
    }
  }

  /** [S:a-leaver-with-no-stored-object-id-is-never-handed-to-a-new-colleague] */
  @Test
  public void disabled_user_without_id_is_refused() {
    for (String link : new String[] { LINK, null }) {
      for (MsgApiUser other : List.of(person("id-x", "ann", "x", true), person("id-x", "x", "ann", true))) {
        realm = new FakeRealm();
        realm.config.put("allowUpdateUpnDomains", "example.com");
        userWithoutId("ann", false, link);
        sync(1, other);
        assertEquals(List.of(), realm.writes);
      }
    }
  }

  @Test
  public void listed_but_disabled_account_is_skipped() {
    userWithoutId("ann", false, LINK);
    sync(0, person("ann", false));
    assertEquals(List.of(), realm.writes);
  }

  /** [S:two-people-who-match-one-user-are-both-refused] */
  @Test
  public void two_claims_refuse_both() {
    userWithoutId("ann", true, LINK);
    sync(2, person("id-1", "ann", "x", true), person("id-2", "y", "ann", true));
    assertEquals(List.of(), realm.writes);
  }

  @Test
  public void two_users_with_one_email_are_both_left_alone() {
    userWithoutId("ann", false, LINK);
    userWithoutId("bob", true, LINK);
    realm.users.get("bob").put("Email", mail("ann"));
    SyncPlan plan = plan(List.of(person("id-x", "x", "ann", false)));
    assertEquals("more than one user matches", plan.matches.get(0).refusal());
    assertEquals(List.of(), plan.missing);
  }

  /** [S:a-leaver-is-switched-off-even-when-their-new-address-belongs-to-another-user] */
  @Test
  public void clash_still_disables() {
    realm.user("ann", true, LINK);
    realm.user("bob", true, null);
    realm.users.get("bob").put("Email", mail("other"));
    sync(1, person("id-ann", "bob", "bob", false));
    assertFalse(realm.enabled("ann"));
    assertTrue(realm.enabled("bob"));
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

  private SyncPlan plan(List<MsgApiUser> people) {
    return new SyncPlan(people, realm.users.entrySet().stream().map(e -> new SyncPlan.RealmUser(e.getKey(),
        (String) e.getValue().get("Username"), (String) e.getValue().get("Email"), (String) e.getValue().get(OBJECT_ID),
        (Boolean) e.getValue().get("Enabled"), e.getValue().get("FederationLink") != null)).toList(),
        List.of("example.com"), false);
  }

  @Test
  public void id_beats_username_beats_email() {
    realm.user("ann", true, LINK);
    userWithoutId("bob", true, LINK);
    userWithoutId("cat", true, LINK);
    List<MsgApiUser> people = List.of(person("id-ann", "bob", "cat", true));
    for (String expected : List.of("ann", "bob", "cat")) {
      assertEquals(expected, plan(people).matches.get(0).user().id());
      realm.users.remove(expected);
    }
  }

  @Test
  public void match_does_not_depend_on_order() {
    realm.user("ann", true, LINK);
    userWithoutId("bob", true, LINK);
    userWithoutId("cat", true, LINK);
    List<MsgApiUser> people = new ArrayList<>(List.of(person("id-ann", "dan", "dan", true),
        person("id-x", "ann", "ann", true), person("id-1", "bob", "y", true), person("id-2", "z", "bob", true),
        person("id-cat", "q", "cat", false), person("id-new", "new", "new", true)));
    List<SyncPlan.Match> expected = plan(people).matches;
    assertEquals(3, expected.stream().filter(m -> m.refusal() != null).count());
    for (int i = 0; i < people.size(); i++) {
      Collections.rotate(people, 1);
      assertEquals(expected, plan(people).matches);
    }
    Collections.reverse(people);
    assertEquals(expected, plan(people).matches);
  }

  /** Both people of the refused match and their user: the user is in the total and not in the number. */
  @Test
  public void refused_match_counts_in_the_total_only() {
    realm.user("gone", true, LINK);
    userWithoutId("ann", true, LINK);
    String refusal = plan(List.of(person("id-1", "ann", "x", false), person("id-2", "y", "ann", false)))
        .getRefusal(new SyncPlan.Limit(0, 0));
    assertTrue(refusal, refusal.contains(" 1 of 2 "));
  }

  /** [S:a-new-colleague-with-a-renamed-person-s-old-address-gets-their-own-user] */
  @Test
  public void old_address_reused_in_the_same_answer() {
    realm.user("ann", true, LINK);
    realm.users.get("ann").put("Groups", Set.of("staff"));
    MsgApiUser[] answer = { person("id-new", "ann", "ann", true), person("id-ann", "smith", "smith", true) };
    sync(1, answer);
    assertUser("ann", "smith", "id-ann", true);
    sync(0, answer);
    assertUser("ann", "smith", "id-ann", true);
    assertEquals(Set.of(), realm.users.get("new " + mail("ann")).get("Groups"));
  }

  @Test
  public void case_differences_match_and_write_nothing() {
    realm.user("ann", true, LINK);
    realm.users.get("ann").putAll(Map.of("Username", "Ann@Example.com", "Email", "ANN@example.com", OBJECT_ID, "ID-Ann"));
    sync(0, person("ann", true));
    assertEquals(List.of(), realm.writes);
  }

  @Test
  public void takeover_domain_ignores_case_and_accepts_either() {
    Function<String, MsgApiUser> signIn = upn -> new MsgApiUser("id-ann", upn, mail("ann"), "ann", "Test", "", true);
    Map<MsgApiUser, String> domains = Map.of(signIn.apply("ann@other.test"), "EXAMPLE.com",
        signIn.apply("Ann@Other.test"), " Other.Test", signIn.apply("ann@third.test"), "other.test");
    Map<String, Integer> failures = domains.entrySet().stream().collect(Collectors.toMap(Map.Entry::getValue, e -> {
      realm = new FakeRealm();
      userWithoutId("ann", true, null);
      realm.config.put("allowUpdateUpnDomains", e.getValue());
      realm.answer.add(e.getKey());
      return realm.sync().getFailed();
    }));
    assertEquals(Map.of("EXAMPLE.com", 0, " Other.Test", 0, "other.test", 1), failures);
  }

  @Test
  public void new_user_is_named_by_email() {
    sync(0, person("id-ann", "a.smith", "ann", true));
    Map<String, Object> user = realm.users.get("new " + mail("ann"));
    assertEquals(mail("ann"), user.get("Username"));
    assertEquals("id-ann", user.get(OBJECT_ID));
  }

  /** A row with no id keeps the user it names from being disabled, and changes nothing else. */
  @Test
  public void missing_id_never_matches_null() {
    userWithoutId("local", true, null);
    realm.user("ann", true, LINK);
    for (String id : new String[] { null, "" }) {
      sync(2, person(id, "x", "x", true), person(id, "ann", "ann", true));
      assertEquals(List.of(), realm.writes);
    }
  }

  @Test
  public void returner_with_id_is_enabled() {
    realm.user("ann", false, LINK);
    sync(0, person("ann", true));
    assertTrue(realm.enabled("ann"));
  }
}
