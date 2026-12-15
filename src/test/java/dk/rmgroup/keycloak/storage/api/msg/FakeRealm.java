package dk.rmgroup.keycloak.storage.api.msg;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.keycloak.events.EventListenerProvider;
import org.keycloak.events.EventListenerProviderFactory;
import org.keycloak.events.admin.AdminEvent;
import org.keycloak.models.GroupModel;
import org.keycloak.models.GroupProvider;
import org.keycloak.models.GroupProviderFactory;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.KeycloakTransactionManager;
import org.keycloak.models.ModelDuplicateException;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RealmProvider;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.models.UserSessionProvider;
import org.keycloak.storage.DatastoreProvider;
import org.keycloak.storage.UserStorageProviderModel;
import org.keycloak.storage.datastore.DefaultDatastoreProvider;
import org.keycloak.storage.user.SynchronizationResult;

/** A realm in memory. A session stages its writes and commits them in close(), as Keycloak does. */
class FakeRealm {
  static final String LINK = "directory-entry";
  static final String OBJECT_ID = "@microsoftObjectId";

  Map<String, Map<String, Object>> users = new TreeMap<>();
  final List<MsgApiUser> answer = new ArrayList<>();
  final List<String> writes = new CopyOnWriteArrayList<>();
  final List<AdminEvent> events = new CopyOnWriteArrayList<>();
  final UserStorageProviderModel config = new UserStorageProviderModel();
  final KeycloakSessionFactory sessions = mock(KeycloakSessionFactory.class);
  final MsgApiUserStorageProviderFactory provider = new MsgApiUserStorageProviderFactory() {
    @Override
    DirectoryReader directoryReader(UserStorageProviderModel model) {
      return (token, groups) -> answer;
    }
  };
  final List<String> signedOut = new CopyOnWriteArrayList<>();
  final AtomicInteger reads = new AtomicInteger();
  boolean unreadable;
  /** Runs once, between the first read of the users and the first write. */
  Runnable afterFirstRead = () -> {
  };

  private final RealmModel realm = mock(RealmModel.class);

  FakeRealm() {
    config.setId(LINK);
    config.setName("directory");
    config.put("removeMissingUsers", "false");
    EventListenerProviderFactory listener = mock(EventListenerProviderFactory.class);
    EventListenerProvider recorder = mock(EventListenerProvider.class, i -> {
      if (i.getArguments().length == 2) {
        events.add(i.getArgument(0));
      }
      return null;
    });
    when(listener.isGlobal()).thenReturn(true);
    when(listener.create(any())).thenReturn(recorder);
    when(sessions.getProviderFactoriesStream(EventListenerProvider.class)).thenAnswer(i -> Stream.of(listener));
    doReturn(mock(GroupProviderFactory.class)).when(sessions).getProviderFactory(GroupProvider.class);
    when(sessions.create()).thenAnswer(i -> open());
  }

  /** Adds a user that equals the person of the same name, and gives its id. Only a linked user has an object id. */
  String user(String name, boolean enabled, String link) {
    users.put(name, new HashMap<>(Map.of("Username", mail(name), "Email", mail(name), "FirstName", name,
        "LastName", "Test", "@mobile", "", "Enabled", enabled, "Groups", Set.of())));
    users.get(name).put("FederationLink", link);
    if (link != null) {
      users.get(name).put(OBJECT_ID, "id-" + name);
    }
    return name;
  }

  /** A top level group of the realm. Its id is its name. */
  static GroupModel group(String name) {
    GroupModel group = mock(GroupModel.class);
    when(group.getId()).thenReturn(name);
    when(group.getName()).thenReturn(name);
    return group;
  }

  static String mail(String name) {
    return name + "@example.com";
  }

  static MsgApiUser person(String name, boolean enabled) {
    return new MsgApiUser("id-" + name, mail(name), mail(name), name, "Test", "", enabled);
  }

  static MsgApiUser person(String id, String signInName, String email, boolean enabled) {
    return new MsgApiUser(id, mail(signInName), mail(email), "ann", "Test", "", enabled);
  }

  SynchronizationResult sync() {
    return provider.sync(sessions, "realm", config);
  }

  boolean enabled(String id) {
    return (Boolean) users.get(id).get("Enabled");
  }

  /** The text of the last event, which has to be of this kind. */
  String lastEvent(String kind) {
    AdminEvent last = events.get(events.size() - 1);
    if (!last.getResourcePath().endsWith("/" + kind)) {
      throw new AssertionError(last.getResourcePath() + " " + last.getRepresentation());
    }
    return last.getRepresentation();
  }

  private KeycloakSession open() {
    Map<String, Map<String, Object>> staged = new TreeMap<>(users);
    Set<String> touched = new HashSet<>();
    AtomicBoolean rollback = new AtomicBoolean();
    KeycloakSession session = mock(KeycloakSession.class);
    KeycloakTransactionManager transaction = mock(KeycloakTransactionManager.class);
    doAnswer(i -> {
      rollback.set(true);
      return null;
    }).when(transaction).setRollbackOnly();
    RealmProvider realms = mock(RealmProvider.class);
    when(realms.getRealm("realm")).thenReturn(realm);
    DefaultDatastoreProvider datastore = mock(DefaultDatastoreProvider.class);
    UserProvider manager = userProvider(staged, touched, false);
    UserProvider local = userProvider(staged, touched, true);
    when(datastore.userLocalStorage()).thenReturn(local);
    UserSessionProvider userSessions = mock(UserSessionProvider.class, i -> {
      if (i.getMethod().getName().equals("removeUserSessions") && i.getArguments().length == 2) {
        signedOut.add(((UserModel) i.getArgument(1)).getId());
      }
      return RETURNS_DEFAULTS.answer(i);
    });
    GroupProvider groups = mock(GroupProvider.class);
    when(groups.getGroupByName(any(), any(), any())).thenAnswer(
        i -> i.getArgument(2).equals("not-in-the-realm") ? null : group(i.getArgument(2)));
    when(session.groups()).thenReturn(groups);
    KeycloakContext context = mock(KeycloakContext.class);
    when(session.getTransactionManager()).thenReturn(transaction);
    when(session.realms()).thenReturn(realms);
    when(session.users()).thenReturn(manager);
    when(session.sessions()).thenReturn(userSessions);
    when(session.getContext()).thenReturn(context);
    when(session.getProvider(DatastoreProvider.class)).thenReturn(datastore);
    when(session.getKeycloakSessionFactory()).thenReturn(sessions);
    doAnswer(i -> {
      if (!rollback.get()) {
        commit(staged, touched);
      }
      return null;
    }).when(session).close();
    return session;
  }

  private synchronized void commit(Map<String, Map<String, Object>> staged, Set<String> touched) {
    Map<String, Map<String, Object>> next = new TreeMap<>(users);
    touched.forEach(id -> next.put(id, staged.get(id)));
    next.values().removeIf(row -> row == null);
    for (String key : List.of("Username", "Email")) {
      Set<String> seen = new HashSet<>();
      if (!next.values().stream().map(row -> (String) row.get(key)).filter(Objects::nonNull)
          .allMatch(value -> seen.add(value.toLowerCase()))) {
        throw new ModelDuplicateException("duplicate " + key);
      }
    }
    users = next;
  }

  /** The manager hides a failed read behind an empty stream, as Keycloak 26.7 does. The local storage throws. */
  private UserProvider userProvider(Map<String, Map<String, Object>> staged, Set<String> touched, boolean local) {
    return mock(UserProvider.class, i -> {
      switch (i.getMethod().getName()) {
        case "searchForUserStream":
          if (unreadable && local) {
            throw new IllegalStateException("no connection");
          }
          if (reads.incrementAndGet() == 1) {
            afterFirstRead.run();
          }
          boolean services = !"false".equals(((Map<?, ?>) i.getArgument(1)).get(UserModel.INCLUDE_SERVICE_ACCOUNT));
          return unreadable && !local ? Stream.empty() : staged.keySet().stream()
              .filter(id -> services || !staged.get(id).containsKey("ServiceAccountClientLink"))
              .map(id -> user(id, staged, touched));
        case "getUserById":
          return staged.get(i.getArgument(1)) == null ? null : user(i.getArgument(1), staged, touched);
        case "getUserByUsername":
        case "getUserByEmail":
          throw new AssertionError("The import has to use the plan");
        case "addUser":
          String name = i.getArgument(1);
          String id = "new " + name;
          staged.put(id, new HashMap<>(Map.of("Username", name, "Enabled", false, "Groups", Set.of())));
          touched.add(id);
          writes.add(id);
          return user(id, staged, touched);
        case "removeUser":
          String removed = ((UserModel) i.getArgument(1)).getId();
          staged.put(removed, null);
          touched.add(removed);
          writes.add("remove " + removed);
          return true;
        default:
          return RETURNS_DEFAULTS.answer(i);
      }
    });
  }

  private UserModel user(String id, Map<String, Map<String, Object>> staged, Set<String> touched) {
    return mock(UserModel.class, i -> {
      String method = i.getMethod().getName();
      boolean attribute = method.endsWith("Attribute");
      String key = attribute ? "@" + i.getArgument(0) : method.replaceFirst("^(get|set|is)", "");
      if (method.equals("getId")) {
        return id;
      }
      @SuppressWarnings("unchecked")
      Set<String> groups = new TreeSet<>((Set<String>) staged.get(id).get("Groups"));
      switch (method) {
        case "getGroupsStream":
          return groups.stream().map(FakeRealm::group);
        case "isMemberOf":
          return groups.contains(((GroupModel) i.getArgument(0)).getId());
        case "joinGroup":
          groups.add(((GroupModel) i.getArgument(0)).getId());
          return write(id, "Groups", groups, staged, touched);
        case "leaveGroup":
          groups.remove(((GroupModel) i.getArgument(0)).getId());
          return write(id, "Groups", groups, staged, touched);
        default:
      }
      if (method.startsWith("set")) {
        return write(id, key, i.getArgument(attribute ? 1 : 0), staged, touched);
      }
      return staged.get(id).containsKey(key) ? staged.get(id).get(key) : RETURNS_DEFAULTS.answer(i);
    });
  }

  private Object write(String id, String key, Object value, Map<String, Map<String, Object>> staged,
      Set<String> touched) {
    if (touched.add(id)) {
      staged.put(id, new HashMap<>(staged.get(id)));
    }
    staged.get(id).put(key, value);
    writes.add(id + "." + key);
    return null;
  }
}
