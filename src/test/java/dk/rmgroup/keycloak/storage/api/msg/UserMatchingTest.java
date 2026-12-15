package dk.rmgroup.keycloak.storage.api.msg;

import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.LINK;
import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.mail;
import static dk.rmgroup.keycloak.storage.api.msg.FakeRealm.person;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.Set;

import org.junit.Test;
import org.keycloak.storage.user.SynchronizationResult;

/** Which user of the realm a person of the directory is, and what the sync writes to it. */
public class UserMatchingTest {

  private final FakeRealm realm = new FakeRealm();

  /** [S:one-person-who-cannot-be-imported-does-not-stop-the-others] */
  @Test
  public void one_commit_failure_stands_alone() {
    realm.user("local", true, null);
    realm.user("bob", true, LINK);
    realm.answer.add(new MsgApiUser(mail("ann"), mail("local"), "Ann", "Test", "", true));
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
}
