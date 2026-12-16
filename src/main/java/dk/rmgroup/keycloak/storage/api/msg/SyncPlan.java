package dk.rmgroup.keycloak.storage.api.msg;

import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_DISABLE_LIMIT_FLOOR;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_DISABLE_LIMIT_PERCENT;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.keycloak.component.ComponentModel;

import com.google.common.base.Strings;

/** What one sync does to the users of the realm, decided from one read of them before the first write. */
final class SyncPlan {

  /** A user of the realm. Linked means that this provider manages it, linkedElsewhere that another one does. */
  record RealmUser(String id, String username, String email, String objectId, boolean enabled, boolean linked,
      boolean linkedElsewhere) {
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

  /** One match for each person, in a fixed order. A person whose account and user are both off may have none. */
  final List<Match> matches = new ArrayList<>();
  /** Linked users whom the answer is missing, enabled or not. */
  final List<RealmUser> missing;
  /** Enabled linked users with the object id of a disabled account that is not imported. They are only disabled. */
  final List<RealmUser> accountOff = new ArrayList<>();
  /** The number of people in the answer. */
  final int fetched;
  private final boolean emptyAnswer;
  private final int total;
  private final int number;

  /** Stored object ids are tried first, then usernames with the sign-in name, then emails with the email. */
  SyncPlan(List<MsgApiUser> rows, List<RealmUser> users, List<String> takeoverDomains,
      boolean removeMissingUsers) {
    Collection<MsgApiUser> people = mergeRows(rows);
    Map<String, List<RealmUser>> byObjectId = index(users, RealmUser::objectId);
    Map<String, List<RealmUser>> byUsername = index(users, RealmUser::username);
    Map<String, List<RealmUser>> byEmail = index(users, RealmUser::email);
    Map<MsgApiUser, List<RealmUser>> found = new LinkedHashMap<>();
    Map<RealmUser, List<MsgApiUser>> claims = new HashMap<>();
    people.stream().sorted(Comparator.comparing((MsgApiUser p) -> key(p.getId())).thenComparing(p -> key(p.getMail()))
        .thenComparing(p -> key(p.getUserPrincipalName()))).forEach(person -> {
          List<RealmUser> first = Stream.of(byObjectId.get(key(person.getId())),
              byUsername.get(key(person.getUserPrincipalName())), byEmail.get(key(person.getMail())))
              .filter(Objects::nonNull).findFirst().orElse(List.of());
          found.put(person, first);
          first.forEach(user -> claims.computeIfAbsent(user, u -> new ArrayList<>()).add(person));
        });

    Map<RealmUser, MsgApiUser> accepted = new HashMap<>();
    found.forEach((person, candidates) -> {
      RealmUser user = candidates.isEmpty() ? null : candidates.get(0);
      if (candidates.size() == 1 && !user.enabled() && !hasId(user) && hasId(person) && !person.getAccountEnabled()) {
        return;
      }
      String refusal = getRefusal(person, candidates, claims, takeoverDomains);
      List<RealmUser> off = refusal == null || !hasId(person) || person.getAccountEnabled() ? List.of()
          : candidates.stream().filter(u -> u.linked() && hasId(u) && mayBe(person, u)).collect(Collectors.toList());
      off.stream().filter(RealmUser::enabled).forEach(accountOff::add);
      if (hasSignInName(person) || user != null && off.isEmpty()) {
        matches.add(new Match(person, user, refusal));
      }
      if (user != null && refusal == null) {
        accepted.put(user, person);
      }
    });

    // A user in a refused match is not missing, unless it has the id of a person who is not listed.
    missing = users.stream().filter(u -> u.linked() && !accepted.containsKey(u)
        && claims.getOrDefault(u, List.of()).stream().noneMatch(person -> !hasId(person) || mayBe(person, u)))
        .collect(Collectors.toList());
    Set<RealmUser> leavers = new HashSet<>(missing);
    // A removal deletes a user that is already disabled too, so it counts as well.
    List<RealmUser> managed = users.stream().filter(u -> removeMissingUsers && leavers.contains(u)
        || u.enabled() && (u.linked()
        || claims.getOrDefault(u, List.of()).stream().anyMatch(p -> isTakeoverAllowed(p, u, takeoverDomains))))
        .collect(Collectors.toList());
    fetched = people.size();
    emptyAnswer = people.stream().noneMatch(SyncPlan::hasSignInName);
    leavers.addAll(accountOff);
    total = managed.size();
    number = (int) managed.stream()
        .filter(u -> leavers.contains(u) || accepted.containsKey(u) && !accepted.get(u).getAccountEnabled()).count();
  }

  /** One person for each object id. A later row is the newer one, and the mapped groups of all rows are kept. */
  private static Collection<MsgApiUser> mergeRows(List<MsgApiUser> rows) {
    Map<String, MsgApiUser> people = new LinkedHashMap<>();
    for (MsgApiUser row : rows) {
      MsgApiUser earlier = people.put(hasId(row) ? "id " + key(row.getId()) : key(row.getUserPrincipalName()), row);
      if (earlier != null) {
        earlier.getGroups().forEach(row::addGroup);
      }
    }
    return people.values();
  }

  private static String getRefusal(MsgApiUser person, List<RealmUser> candidates,
      Map<RealmUser, List<MsgApiUser>> claims, List<String> takeoverDomains) {
    if (!hasId(person)) {
      return "the directory gives no object id";
    }
    if (!hasSignInName(person)) {
      return "the directory gives no sign-in name";
    }
    if (candidates.isEmpty()) {
      return null;
    }
    RealmUser user = candidates.get(0);
    if (candidates.size() > 1) {
      return "more than one user matches";
    }
    if (!mayBe(person, user)) {
      return "the user that matches has the object id of another person";
    }
    if (!user.enabled() && !hasId(user)) {
      return "the user that matches is disabled and has no object id";
    }
    if (claims.get(user).stream().filter(p -> mayBe(p, user)).count() > 1) {
      return "another person matches the same user";
    }
    if (user.linkedElsewhere()) {
      return "the user that matches is linked to another provider";
    }
    if (!user.linked() && !isTakeoverAllowed(person, user, takeoverDomains)) {
      return "the user that matches is not linked to this provider, and no takeover domain allows it";
    }
    return null;
  }

  private static boolean mayBe(MsgApiUser person, RealmUser user) {
    return !hasId(user) || key(user.objectId()).equals(key(person.getId()));
  }

  private static boolean hasId(MsgApiUser person) {
    return !Strings.isNullOrEmpty(person.getId());
  }

  private static boolean hasSignInName(MsgApiUser person) {
    return !Strings.isNullOrEmpty(person.getUserPrincipalName());
  }

  static boolean hasId(RealmUser user) {
    return !Strings.isNullOrEmpty(user.objectId());
  }

  private static Map<String, List<RealmUser>> index(List<RealmUser> users, Function<RealmUser, String> field) {
    return users.stream().filter(u -> !Strings.isNullOrEmpty(field.apply(u)))
        .collect(Collectors.groupingBy(u -> key(field.apply(u))));
  }

  private static String key(String value) {
    return Strings.nullToEmpty(value).toLowerCase(Locale.ROOT);
  }

  /** A name or email that matches has to be on a domain. For a match by object id, either one of the user may be. */
  private static boolean isTakeoverAllowed(MsgApiUser person, RealmUser user, List<String> domains) {
    boolean byUsername = hasId(user) || key(user.username()).equals(key(person.getUserPrincipalName()));
    boolean byEmail = hasId(user) || key(user.email()).equals(key(person.getMail()));
    return !user.linkedElsewhere() && domains.stream().anyMatch(d ->
        byUsername && key(user.username()).endsWith("@" + d) || byEmail && key(user.email()).endsWith("@" + d));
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
