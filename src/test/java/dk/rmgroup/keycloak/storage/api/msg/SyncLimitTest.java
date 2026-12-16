package dk.rmgroup.keycloak.storage.api.msg;

import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.LINK;
import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.OBJECT_ID;
import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.person;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URL;
import java.util.Date;
import java.util.List;
import java.util.Map;

import org.json.JSONObject;
import org.junit.Test;
import org.keycloak.component.ComponentValidationException;
import org.keycloak.storage.user.SynchronizationResult;

/** A sync changes nobody when the directory answer is not complete or would disable too many people. */
public class SyncLimitTest {

  private final FakeRealm realm = new FakeRealm();

  /** A realm of this many linked users. The answer leaves out some people and marks others as disabled. */
  private void realm(int users, int missing, int disabled) {
    for (int i = 0; i < users; i++) {
      realm.user("p" + i, true, LINK);
      if (i >= missing) {
        realm.answer.add(person("p" + i, i >= missing + disabled));
      }
    }
  }

  @Test
  public void a_missing_person_is_disabled() {
    realm(3, 1, 0);
    assertEquals(1, realm.sync().getUpdated());
    realm.lastEvent("sync-finished");
    assertFalse(realm.enabled("p0"));
    assertEquals(List.of("p0.Enabled"), realm.writes);
    assertEquals(List.of("p0"), realm.signedOut);
  }

  private void limit(String percent, String floor) {
    realm.config.put("disableLimitPercent", percent);
    realm.config.put("disableLimitFloor", floor);
  }

  private void assertRefused(int number) {
    Map<String, Map<String, Object>> before = realm.users;
    SynchronizationResult result = realm.sync();
    assertEquals(1, result.getFailed());
    assertTrue(realm.lastEvent("sync-error"), realm.lastEvent("sync-error").contains(" " + number + " of "));
    assertTrue(realm.events.stream().noneMatch(e -> e.getResourcePath().endsWith("sync-finished")));
    assertEquals(List.of(), realm.writes);
    assertEquals(before, realm.users);
  }

  private void assertApplied(int disabled) {
    assertEquals(0, realm.sync().getFailed());
    realm.lastEvent("sync-finished");
    assertEquals(disabled, realm.users.keySet().stream().filter(id -> !realm.enabled(id)).count());
  }

  /** [S:an-answer-over-both-limits-changes-nobody] */
  @Test
  public void six_of_50_mixed_is_refused() {
    realm(50, 3, 3);
    limit("10", "5");
    assertRefused(6);
  }

  @Test
  public void six_of_59_is_refused() {
    realm(59, 6, 0);
    limit("10", "5");
    assertRefused(6);
  }

  /** [S:a-small-number-of-leavers-is-applied-in-a-small-realm] */
  @Test
  public void five_of_20_is_applied() {
    realm(20, 3, 2);
    limit("10", "5");
    assertApplied(5);
  }

  /** [S:leavers-at-exactly-ten-percent-are-applied] */
  @Test
  public void six_of_60_is_applied() {
    realm(60, 3, 3);
    limit("10", "5");
    assertApplied(6);
  }

  @Test
  public void no_option_set_applies_six_of_20() {
    realm(20, 3, 3);
    assertApplied(6);
  }

  @Test
  public void uncountable_users_refuse_the_sync() {
    realm(20, 1, 1);
    realm.answer.add(person("new", true));
    realm.unreadable = true;
    assertEquals(1, realm.sync().getFailed());
    realm.lastEvent("sync-error");
    assertEquals(List.of(), realm.writes);
  }

  @Test
  public void unreadable_user_page_refuses_the_sync() {
    realm(3, 0, 0);
    SynchronizationResult result = realm.provider.runSync(realm.sessions, "realm", realm.config, (token, groups) -> {
      throw new java.io.IOException("500");
    });
    assertEquals(1, result.getFailed());
    realm.lastEvent("sync-error");
    assertEquals(List.of(), realm.writes);
  }

  /** [S:an-empty-directory-answer-changes-nobody] */
  @Test
  public void empty_answer_is_refused() {
    realm(3, 3, 0);
    assertRefused(3);
    JSONObject guest = new JSONObject(Map.of("mail", "g@example.com", "userType", "Guest"));
    assertFalse("an answer of guests is empty",
        MsgApiUserStorageProviderFactory.isImportable(guest, List.of("example.com")));
  }

  /** [S:a-partly-read-directory-changes-nobody] */
  @Test
  public void broken_next_link_throws() throws Exception {
    realm(3, 1, 0);
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    String base = "http://127.0.0.1:" + server.getAddress().getPort();
    Map<String, String> links = Map.of("/bad", "not a link", "/page1", base + "/page2");
    server.createContext("/", exchange -> {
      String link = links.get(exchange.getRequestURI().getPath());
      byte[] body = new JSONObject().put("value", List.of(new JSONObject())).put("@odata.nextLink", link).toString()
          .getBytes();
      exchange.sendResponseHeaders(link == null ? 500 : 200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    server.start();
    try {
      for (String path : links.keySet()) {
        SynchronizationResult result = realm.provider.runSync(realm.sessions, "realm", realm.config, (token, groups) -> {
          MsgApiUserStorageProviderFactory.fetchAllEntitiesFromMsgGetEndpoint(new URL(base + path), token);
          return realm.answer;
        });
        assertEquals(path, 1, result.getFailed());
        realm.lastEvent("sync-error");
        assertEquals("no user changes", List.of(), realm.writes);
      }
    } finally {
      server.stop(0);
    }
  }

  @Test
  public void refused_answer_writes_nothing() {
    realm(50, 3, 3);
    realm.answer.add(person("new", true));
    realm.users.get("p49").put("LastName", "Old");
    limit("10", "5");
    assertRefused(6);
  }

  @Test
  public void refusal_event_holds_the_number_and_no_name() {
    realm(50, 3, 3);
    limit("10", "5");
    assertRefused(6);
    String event = realm.lastEvent("sync-error");
    assertFalse(event, event.contains("@") || event.matches(".*\\bp\\d.*"));
  }

  @Test
  public void old_leavers_do_not_count() {
    realm(50, 0, 0);
    for (int i = 0; i < 10; i++) {
      realm.user("old" + i, false, LINK);
    }
    limit("10", "5");
    assertApplied(10);
  }

  @Test
  public void disabled_users_are_not_in_the_total() {
    realm(50, 6, 0);
    for (int i = 0; i < 20; i++) {
      realm.user("old" + i, false, LINK);
    }
    limit("10", "5");
    assertRefused(6);
  }

  @Test
  public void local_users_are_not_in_the_total() {
    realm(50, 6, 0);
    for (int i = 0; i < 20; i++) {
      realm.user("local" + i, true, null);
    }
    limit("10", "5");
    assertRefused(6);
  }

  /** [S:the-first-sync-counts-the-people-it-would-take-over] */
  @Test
  public void takeovers_count_by_sign_in_name() {
    realm(50, 0, 6);
    unlink();
    realm.config.put("allowUpdateUpnDomains", "example.com");
    limit("10", "5");
    assertRefused(6);
  }

  @Test
  public void takeovers_count_by_email() {
    realm(50, 0, 6);
    unlink();
    realm.users.values().forEach(row -> row.put("Username", "old " + row.get("Username")));
    realm.config.put("allowUpdateUpnDomains", "example.com");
    limit("10", "5");
    assertRefused(6);
  }

  private void unlink() {
    realm.users.values().forEach(row -> row.put("FederationLink", null));
    realm.users.values().forEach(row -> row.remove(OBJECT_ID));
  }

  @Test
  public void no_takeover_option_means_not_counted() {
    realm(50, 0, 6);
    unlink();
    limit("10", "5");
    assertEquals("each is refused alone, as before", 50, realm.sync().getFailed());
    realm.lastEvent("sync-finished");
  }

  /** Without the option a missing user is removed, as upstream does. */
  @Test
  public void listed_local_users_without_the_takeover_option_are_not_in_the_total() {
    realm(50, 6, 0);
    for (int i = 0; i < 20; i++) {
      realm.user("local" + i, true, null);
      realm.answer.add(person("local" + i, true));
    }
    limit("10", "5");
    assertRefused(6);
  }

  @Test
  public void removals_count() {
    realm(50, 6, 0);
    realm.config.getConfig().remove("removeMissingUsers");
    limit("10", "5");
    assertRefused(6);
    limit("12", "5");
    assertEquals(6, realm.sync().getRemoved());
    assertEquals(44, realm.users.size());
  }

  @Test
  public void removals_of_disabled_users_count() {
    realm(20, 0, 0);
    for (int i = 0; i < 30; i++) {
      realm.user("old" + i, false, LINK);
    }
    realm.config.put("removeMissingUsers", "true");
    limit("10", "5");
    assertRefused(30);
    assertTrue(realm.lastEvent("sync-error").contains("30 of 50 users"));
    realm.config.put("removeMissingUsers", "false");
    assertApplied(30);
  }

  @Test
  public void users_of_another_provider_are_left_alone() {
    realm(3, 0, 0);
    realm.user("other", true, "another-entry");
    assertApplied(0);
    assertEquals(List.of(), realm.writes);
  }

  @Test
  public void empty_realm_imports() {
    realm.answer.add(person("new", true));
    limit("10", "5");
    assertEquals(1, realm.sync().getAdded());
    assertApplied(0);
  }

  @Test
  public void full_and_changed_sync_agree() {
    realm(3, 3, 0);
    assertRefused(3);
    assertEquals(1, realm.provider.syncSince(new Date(), realm.sessions, "realm", realm.config).getFailed());
    realm.lastEvent("sync-error");
    assertEquals(List.of(), realm.writes);
  }

  @Test
  public void invalid_limits_are_rejected() {
    for (String key : List.of("authority", "clientId", "secret", "scope", "msgBaseUrl")) {
      realm.config.put(key, "x");
    }
    realm.config.put("importUsersNotInMappedGroups", "true");
    for (String[] bad : new String[][] { { "10", "" }, { "", "5" }, { "-1", "5" }, { "10", "-1" }, { "ten", "5" } }) {
      limit(bad[0], bad[1]);
      assertThrows(String.join("/", bad), ComponentValidationException.class,
          () -> realm.provider.validateConfiguration(null, null, realm.config));
      realm(1, 0, 0);
      assertEquals("the sync also refuses it", 1, realm.sync().getFailed());
      realm.lastEvent("sync-error");
    }
    limit("10", "5");
    realm.provider.validateConfiguration(null, null, realm.config);
    limit("", "");
    realm.provider.validateConfiguration(null, null, realm.config);
  }
}
