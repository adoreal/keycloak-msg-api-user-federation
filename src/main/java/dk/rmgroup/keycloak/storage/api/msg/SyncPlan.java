package dk.rmgroup.keycloak.storage.api.msg;

import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_DISABLE_LIMIT_FLOOR;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_DISABLE_LIMIT_PERCENT;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.keycloak.component.ComponentModel;

import com.google.common.base.Strings;

/** What one sync does to the users of the realm, decided from one read of them before the first write. */
final class SyncPlan {

  /** A user of the realm. Linked means that this provider manages it. */
  record RealmUser(String id, String username, String objectId, boolean enabled, boolean linked) {
  }

  /** A person, the user they are (null for a new one), and why they may not be imported (null when they may). */
  record Match(MsgApiUser person, RealmUser user, String refusal) {
  }

  /** A sync may not disable more people than both numbers allow. */
  record Limit(int percent, int floor) {

    /** Null when neither option is set: there is no limit. */
    static Limit of(ComponentModel config) {
      String percent = config.get(CONFIG_KEY_DISABLE_LIMIT_PERCENT);
      String floor = config.get(CONFIG_KEY_DISABLE_LIMIT_FLOOR);
      if (Strings.isNullOrEmpty(percent) && Strings.isNullOrEmpty(floor)) {
        return null;
      }
      try {
        Limit limit = new Limit(Integer.parseInt(percent), Integer.parseInt(floor));
        if (limit.percent >= 0 && limit.floor >= 0) {
          return limit;
        }
      } catch (NumberFormatException e) {
        // falls through to the one message for every invalid combination
      }
      throw new ConfigException("The two disable limits must both be empty or both be whole numbers of 0 or more!");
    }

    boolean isExceeded(int number, int total) {
      return 100L * number > (long) percent * total && number > floor;
    }
  }

  final List<Match> matches;
  /** Linked users whom the answer is missing, enabled or not. */
  final List<RealmUser> missing;
  private final boolean emptyAnswer;
  private final int total;
  private final int number;

  SyncPlan(List<MsgApiUser> people, List<RealmUser> users, List<String> takeoverDomains,
      boolean removeMissingUsers) {
    Map<String, MsgApiUser> peopleByName = people.stream()
        .collect(Collectors.toMap(MsgApiUser::getUserPrincipalName, Function.identity(), (a, b) -> a));
    Map<String, RealmUser> usersByName = users.stream()
        .collect(Collectors.toMap(RealmUser::username, Function.identity()));
    matches = people.stream().map(person -> {
      RealmUser user = usersByName.get(person.getUserPrincipalName());
      boolean refused = user != null && !user.linked()
          && !isTakeoverAllowed(person.getUserPrincipalName(), takeoverDomains);
      return new Match(person, user,
          refused ? "the user that matches is not linked to this provider, and no takeover domain allows it" : null);
    }).collect(Collectors.toList());
    missing = users.stream().filter(u -> u.linked() && !peopleByName.containsKey(u.username()))
        .collect(Collectors.toList());
    // A removal deletes a user that is already disabled too, so it counts as well.
    Set<RealmUser> removals = removeMissingUsers ? new HashSet<>(missing) : Set.of();
    List<RealmUser> managed = users.stream().filter(u -> removals.contains(u) || u.enabled() && (u.linked()
        || peopleByName.containsKey(u.username()) && isTakeoverAllowed(u.username(), takeoverDomains)))
        .collect(Collectors.toList());
    emptyAnswer = people.isEmpty();
    total = managed.size();
    number = (int) managed.stream().map(u -> peopleByName.get(u.username()))
        .filter(person -> person == null || !person.getAccountEnabled()).count();
  }

  static boolean hasId(RealmUser user) {
    return !Strings.isNullOrEmpty(user.objectId());
  }

  private static boolean isTakeoverAllowed(String userPrincipalName, List<String> takeoverDomains) {
    return takeoverDomains != null && takeoverDomains.stream().anyMatch(d -> userPrincipalName.endsWith("@" + d));
  }

  /** Why this sync may not write anything, with numbers and no names. Null when it may. */
  String getRefusal(Limit limit) {
    if (!emptyAnswer && (limit == null || !limit.isExceeded(number, total))) {
      return null;
    }
    return String.format("Sync refused, no user is changed: %s%d of %d users would be disabled or removed.",
        emptyAnswer ? "the directory answer holds no person to import, and " : "", number, total);
  }
}
