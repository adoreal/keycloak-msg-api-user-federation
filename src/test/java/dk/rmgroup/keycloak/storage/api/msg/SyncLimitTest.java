package dk.rmgroup.keycloak.storage.api.msg;

import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.LINK;
import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.person;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URL;
import java.util.List;
import java.util.Map;

import org.json.JSONObject;
import org.junit.Test;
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
}
