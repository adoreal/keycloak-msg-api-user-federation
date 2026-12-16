package dk.rmgroup.keycloak.storage.api.msg;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.jboss.logging.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.keycloak.component.ComponentModel;
import org.keycloak.component.ComponentValidationException;
import org.keycloak.email.EmailException;
import org.keycloak.email.EmailSenderProvider;
import org.keycloak.models.GroupModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.provider.ProviderConfigProperty;
import org.keycloak.provider.ProviderConfigurationBuilder;
import org.keycloak.storage.StoreSyncEvent;
import org.keycloak.storage.UserStoragePrivateUtil;
import org.keycloak.storage.UserStorageProviderFactory;
import org.keycloak.storage.UserStorageProviderModel;
import org.keycloak.storage.user.ImportSynchronization;
import org.keycloak.storage.user.SynchronizationResult;
import org.springframework.scheduling.support.CronExpression;

import com.google.common.base.Strings;
import com.microsoft.aad.msal4j.ClientCredentialFactory;
import com.microsoft.aad.msal4j.ClientCredentialParameters;
import com.microsoft.aad.msal4j.ConfidentialClientApplication;
import com.microsoft.aad.msal4j.IAuthenticationResult;

import dk.rmgroup.keycloak.storage.api.msg.SyncPlan.RealmUser;

import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.ATTRIBUTE_OBJECT_ID;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_DEFAULT_AUTHORITY;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_DEFAULT_MSG_URL;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_DEFAULT_SCOPE;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_ALLOW_UPDATE_UPN_DOMAINS;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_AUTHORITY;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_CLIENT_ID;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_DO_NOT_OVERRIDE_MOBILE_WITH_EMPTY;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_ENABLE_FULL_SYNC_WITH_SPECIFIC_TIME;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_FULL_SYNC_SPECIFIC_TIME;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_GROUPS_FOR_USERS_NOT_IN_MAPPED_GROUPS;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_GROUP_MAP;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_IMPORT_USERS_NOT_IN_MAPPED_GROUPS;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_MSG_BASE_URL;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_ONLY_USE_GROUPS_IN_GROUP_MAP;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_SCOPE;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_SECRET;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_DISABLE_LIMIT_FLOOR;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_DISABLE_LIMIT_PERCENT;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_REMOVE_MISSING_USERS;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_IMPORT_UPN_DOMAINS;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_SYNC_ERROR_EMAIL;
import static dk.rmgroup.keycloak.storage.api.msg.MsgApiUserStorageProviderConstants.CONFIG_KEY_VALIDATE_AUTHORITY;

public class MsgApiUserStorageProviderFactory
    implements UserStorageProviderFactory<MsgApiUserStorageProvider>, ImportSynchronization {

  protected final List<ProviderConfigProperty> configMetadata;

  private static final Logger logger = Logger.getLogger(MsgApiUserStorageProviderFactory.class);

  private static final String GRAPH_USER_FIELDS = "id,userPrincipalName,mail,givenName,surname,mobilePhone,accountEnabled,userType";

  public MsgApiUserStorageProviderFactory() {
    configMetadata = ProviderConfigurationBuilder.create()
        .property()
        .name(CONFIG_KEY_AUTHORITY)
        .label("Authority")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText(
            "The STS endpoint for user to authenticate. Usually https://login.microsoftonline.com/{tenant} for public cloud, where {tenant} is the name of your tenant or your tenant Id.")
        .defaultValue(CONFIG_DEFAULT_AUTHORITY)
        .add()
        .property()
        .name(CONFIG_KEY_CLIENT_ID)
        .label("Client ID")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText(
            "Is the Application (client) ID for the application registered in the Azure portal. You can find this value in the app's Overview page in the Azure portal.")
        .add()
        .property()
        .name(CONFIG_KEY_SECRET)
        .label("Secret")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText("Is the client secret created for the application in Azure portal.")
        .add()
        .property()
        .name(CONFIG_KEY_SCOPE)
        .label("Scope")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText(
            "With client credentials flows the scope is ALWAYS of the shape \"resource/.default\", as the application permissions need to be set statically (in the portal), and then granted by a tenant administrator. Don't change this setting unless you know what you are doing.")
        .defaultValue(CONFIG_DEFAULT_SCOPE)
        .add()
        .property()
        .name(CONFIG_KEY_MSG_BASE_URL)
        .label("Microsoft Graph API Base Url")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText("Base URL of the Microsoft Graph API endpoints.")
        .defaultValue(CONFIG_DEFAULT_MSG_URL)
        .add()
        .property()
        .name(CONFIG_KEY_ALLOW_UPDATE_UPN_DOMAINS)
        .label("Allow taking over users from UPN domains")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText(
            "Allow taking over federation for users whose UPN or mail is on one of the domains in this comma separated list. Note that this may overwrite data on existing users in the database!")
        .add()
        .property()
        .name(CONFIG_KEY_GROUP_MAP)
        .label("Group map")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText(
            "Specify the group map using a json object like this: {\"MSG Group 1\": \"/Keycoak Group 1\", \"MSG Group 2\": \"/Keycoak Group 2\"}, remember that group names are case sensitive!")
        .add()
        .property()
        .name(CONFIG_KEY_IMPORT_USERS_NOT_IN_MAPPED_GROUPS)
        .label("Import users not in mapped groups")
        .type(ProviderConfigProperty.BOOLEAN_TYPE)
        .helpText(
            "Turn this ON if you would like to also import users that are not members of any of the mapped groups.")
        .add()
        .property()
        .name(CONFIG_KEY_GROUPS_FOR_USERS_NOT_IN_MAPPED_GROUPS)
        .label("Groups for users not in mapped groups")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText(
            "Comma separated list of Keycloak groups to be assigned to users who are not members of any of the mapped groups.")
        .add()
        .property()
        .name(
            CONFIG_KEY_ONLY_USE_GROUPS_IN_GROUP_MAP)
        .label("Only handle groups in group map")
        .type(ProviderConfigProperty.BOOLEAN_TYPE)
        .helpText(
            "Disregard any and all groups not mentioned above")
        .add()
        .property()
        .name(CONFIG_KEY_DO_NOT_OVERRIDE_MOBILE_WITH_EMPTY)
        .label("Do not override mobile numbers with empty value")
        .type(ProviderConfigProperty.BOOLEAN_TYPE)
        .helpText("If enabled, the mobile phone number will not be overridden if the new value is empty.")
        .add()
        .property()
        .name(CONFIG_KEY_ENABLE_FULL_SYNC_WITH_SPECIFIC_TIME)
        .label("Enable full sync with specific time")
        .type(ProviderConfigProperty.BOOLEAN_TYPE)
        .helpText("If enabled, a full synchronization will be performed at the specified time.")
        .add()
        .property()
        .name(CONFIG_KEY_FULL_SYNC_SPECIFIC_TIME)
        .label("Full sync specific time cron string")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText(
            "Specify the time at which a full synchronization should be performed. Use a cron string format. Default is set to 2 at night every day. The first number is the seconds. The second number is the minutes. The third number is the hours. The remaining numbers represent the day of the month, month, and day of the week respectively. '*' means any value for that field. A '/' indicates increments for that field. You can see examples in https://crontab.guru/ or https://devhints.io/cron. Just remember to add a 0 for the seconds since they do not have secounds.")
        .defaultValue("0 0 2 */1 * *")
        .add()
        .property()
        .name(CONFIG_KEY_REMOVE_MISSING_USERS)
        .label("Remove users missing from the directory")
        .type(ProviderConfigProperty.BOOLEAN_TYPE)
        .helpText(
            "ON: a user linked to this provider that no longer exists in the directory is deleted. OFF: the user is disabled and their sessions are ended instead; groups and history are kept.")
        .defaultValue("true")
        .add()
        .property()
        .name(CONFIG_KEY_IMPORT_UPN_DOMAINS)
        .label("Import only UPN domains")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText(
            "Comma separated list of domains. When set, only Member accounts whose userPrincipalName or mail is on one of these domains are imported; guests and other domains are skipped. Empty imports every account with a mail.")
        .add()
        .property()
        .name(CONFIG_KEY_SYNC_ERROR_EMAIL)
        .label("Email sync errors to")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText("Address that receives an email when a synchronization fails, through the realm's SMTP settings. Empty sends nothing.")
        .add()
        .property()
        .name(CONFIG_KEY_VALIDATE_AUTHORITY)
        .label("Validate authority")
        .type(ProviderConfigProperty.BOOLEAN_TYPE)
        .helpText("ON: the authority is validated through Microsoft's instance discovery (keep ON for login.microsoftonline.com). OFF skips instance discovery and validation, only for a private or test authority that Microsoft does not know.")
        .defaultValue("true")
        .add()
        .property()
        .name(CONFIG_KEY_DISABLE_LIMIT_PERCENT)
        .label("Disable limit, percentage")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText(
            "A synchronization changes nobody when it would disable or remove more than this percentage of the users of this provider, and also more people than \"Disable limit, number\". Set both or neither. Empty means no limit.")
        .add()
        .property()
        .name(CONFIG_KEY_DISABLE_LIMIT_FLOOR)
        .label("Disable limit, number")
        .type(ProviderConfigProperty.STRING_TYPE)
        .helpText("The number of people that a synchronization may always disable or remove, whatever the percentage is.")
        .add()
        .build();
  }

  @Override
  public void postInit(KeycloakSessionFactory factory) {
    MsgApiUserStorageEventListener MsgApiUserStorageEventListener = new MsgApiUserStorageEventListener(factory);
    factory.register(MsgApiUserStorageEventListener);
  }

  @Override
  public String getId() {
    return "msg";
  }

  @Override
  public List<ProviderConfigProperty> getConfigProperties() {
    return configMetadata;
  }

  @Override
  public MsgApiUserStorageProvider create(KeycloakSession ksession, ComponentModel model) {
    return new MsgApiUserStorageProvider();
  }

  @Override
  public SynchronizationResult sync(KeycloakSessionFactory sessionFactory, String realmId,
      UserStorageProviderModel model) {
    return syncImpl(sessionFactory, realmId, model);
  }

  @Override
  public SynchronizationResult syncSince(Date lastSync, KeycloakSessionFactory sessionFactory, String realmId,
      UserStorageProviderModel model) {
    return syncImpl(sessionFactory, realmId, model);
  }

  @Override
  public void validateConfiguration(KeycloakSession session, RealmModel realm, ComponentModel config)
      throws ComponentValidationException {
    if (!config.contains(CONFIG_KEY_AUTHORITY)) {
      throw new ComponentValidationException("Authority is required!");
    }
    if (!config.contains(CONFIG_KEY_CLIENT_ID)) {
      throw new ComponentValidationException("Client ID is required!");
    }
    if (!config.contains(CONFIG_KEY_SECRET)) {
      throw new ComponentValidationException("Secret is required!");
    }
    if (!config.contains(CONFIG_KEY_SCOPE)) {
      throw new ComponentValidationException("Scope is required!");
    }
    if (!config.contains(CONFIG_KEY_MSG_BASE_URL)) {
      throw new ComponentValidationException("Microsoft Graph API Base Url is required!");
    }
    if (config.get(CONFIG_KEY_ENABLE_FULL_SYNC_WITH_SPECIFIC_TIME, false) && !config.contains(CONFIG_KEY_FULL_SYNC_SPECIFIC_TIME)) {
      throw new ComponentValidationException("Full sync specific time is required when full sync with specific time is enabled!");
    }

    if (config.get(CONFIG_KEY_ENABLE_FULL_SYNC_WITH_SPECIFIC_TIME, false) && config.contains(CONFIG_KEY_FULL_SYNC_SPECIFIC_TIME)) {
      String fullSyncSpecificTime = config.get(CONFIG_KEY_FULL_SYNC_SPECIFIC_TIME);
      if (fullSyncSpecificTime == null || fullSyncSpecificTime.isEmpty()) {
        throw new ComponentValidationException("Full sync specific time must be specified when full sync with specific time is enabled!");
      }

      if (!CronExpression.isValidExpression(fullSyncSpecificTime)) {
        throw new ComponentValidationException("Full sync specific time must be a valid cron expression!");
      }
    }

    if (!"-1".equals(config.get("fullSyncPeriod", "")) && config.get(CONFIG_KEY_ENABLE_FULL_SYNC_WITH_SPECIFIC_TIME, false)){
      throw new ComponentValidationException("Cannot enable both periodic full sync and full sync with specific time simultaneously!");
    }

    if (!"-1".equals(config.get("changedSyncPeriod", "")) && config.get(CONFIG_KEY_ENABLE_FULL_SYNC_WITH_SPECIFIC_TIME, false)) {
      throw new ComponentValidationException("Cannot enable both periodic changed users sync and full sync with specific time simultaneously!");
    }

    try {
      SyncPlan.Limit.of(config);
    } catch (ConfigException e) {
      throw new ComponentValidationException(e.getMessage());
    }

    GroupMapConfig groupMapConfig = getGroupMapConfig(session, realm, config);

    if (!groupMapConfig.errors.isEmpty() || !groupMapConfig.criticalErrors.isEmpty()) {
      List<String> allErrors = new ArrayList<>();
      allErrors.addAll(groupMapConfig.errors);
      allErrors.addAll(groupMapConfig.criticalErrors);
      throw new ComponentValidationException(
          String.format("Errors found in Group map: %s", String.join(", ", allErrors)));
    }

    if (groupMapConfig.groupMap.isEmpty() && !config.get(CONFIG_KEY_IMPORT_USERS_NOT_IN_MAPPED_GROUPS, false)) {
      throw new ComponentValidationException(
          "You must turn ON \"Import users not in mapped groups\", when Group map is not specified!");
    }

    if (config.contains(CONFIG_KEY_GROUPS_FOR_USERS_NOT_IN_MAPPED_GROUPS)
        && !config.get(CONFIG_KEY_IMPORT_USERS_NOT_IN_MAPPED_GROUPS, false)) {
      throw new ComponentValidationException(
          "\"Groups for users not in mapped groups\" is not applicable, when \"Import users not in mapped groups\" is turned OFF!");
    }

    // For some reason enabled is set to 't' when saving configuration.
    // This will cause provider and linked users to get disabled and subsequent
    // periodic syncs not to run,
    // so we work around that by setting enabled to "true" in the
    // validateConfiguration.
    // This was not necessary prior to version 21
    String enabled = config.getConfig().getFirst("enabled");

    if ("t".equals(enabled)) {
      logger.debug("enabled is set to 't'. Will change it to 'true' as a workaround");
      config.getConfig().put("enabled", Arrays.asList("true"));
    }
  }

  @Override
  public void onUpdate(KeycloakSession session, RealmModel realm, ComponentModel oldModel, ComponentModel newModel) {
    // Periodic sync is normally only refreshed if there are changes to sync
    // intervals.
    // This means that other changes to the config is not applied to the periodic
    // sync,
    // until a restart or a change to the sync intervals.
    // So this code ensures that we refresh periodic sync upon any change to the
    // config
    if (!Objects.equals(oldModel.getConfig(), newModel.getConfig())) {
      UserStorageProviderModel oldProvider = new UserStorageProviderModel(oldModel);
      UserStorageProviderModel newProvider = new UserStorageProviderModel(newModel);

      // Only refresh periodic sync here if the intervals have not changed, otherwise
      // it would be done twice.
      // It might not do any harm, but there is no need to make Keycloak do more work
      // than necesary
      if (oldProvider.getChangedSyncPeriod() == newProvider.getChangedSyncPeriod()
          && oldProvider.getFullSyncPeriod() == newProvider.getFullSyncPeriod()) {
        logger.debug("Ensure periodic sync is refreshed if there are any changes to the config");
        StoreSyncEvent.fire(session, realm, newProvider, false);
      }
    }
  }

  private SynchronizationResult syncImpl(KeycloakSessionFactory sessionFactory, String realmId,
      UserStorageProviderModel model) {
    return runSync(sessionFactory, realmId, model, directoryReader(model));
  }

  /** Reads the whole directory. A test can give its own answer here. */
  interface DirectoryReader {
    default String getToken() throws Exception {
      return "";
    }

    List<MsgApiUser> getUsers(String token, GroupMapConfig groupMapConfig) throws Exception;
  }

  DirectoryReader directoryReader(UserStorageProviderModel model) {
    return new DirectoryReader() {
      @Override
      public String getToken() throws Exception {
        return getMsgApiToken(model.get(CONFIG_KEY_AUTHORITY), model.get(CONFIG_KEY_CLIENT_ID),
            model.get(CONFIG_KEY_SECRET), model.get(CONFIG_KEY_SCOPE), model.get(CONFIG_KEY_VALIDATE_AUTHORITY, true));
      }

      @Override
      public List<MsgApiUser> getUsers(String token, GroupMapConfig groupMapConfig) throws Exception {
        return getMsgApiUsers(model.get(CONFIG_KEY_MSG_BASE_URL), token, groupMapConfig,
            model.get(CONFIG_KEY_IMPORT_USERS_NOT_IN_MAPPED_GROUPS, false),
            parseDomains(model.get(CONFIG_KEY_IMPORT_UPN_DOMAINS)));
      }
    };
  }

  SynchronizationResult runSync(KeycloakSessionFactory sessionFactory, String realmId,
      UserStorageProviderModel model, DirectoryReader directory) {
    MsgAdminEventLogger adminEventLogger = new MsgAdminEventLogger(sessionFactory, realmId);

    KeycloakSession session = sessionFactory.create();

    RealmModel realm = session.realms().getRealm(realmId);

    EmailSenderProvider emailSenderProvider = session.getProvider(EmailSenderProvider.class);

    try {
      adminEventLogger.log(String.format("user-storage/%s/sync-starting", model.getName()),
          String.format("Starting MSG user synchronization for '%s'", model.getName()));
    } catch (Exception e) {
      logger.errorf(e, "MSG error logging");
    }

    SynchronizationResult synchronizationResult = new SynchronizationResult();
    List<String> errors = new ArrayList<>();

    boolean hasImportFinished = false;
    String errorEvent = "See server log for more details!";

    try {
      SyncPlan.Limit limit = SyncPlan.Limit.of(model);
      String token = directory.getToken();

      GroupMapConfig groupMapConfig = getGroupMapConfig(sessionFactory, realmId, model);

      // A group that the realm does not have counts too: without it, its members look like people who left.
      List<String> groupErrors = new ArrayList<>(groupMapConfig.criticalErrors);
      groupErrors.addAll(groupMapConfig.errors);
      if (!groupErrors.isEmpty()) {
        throw new ConfigException(String.format("Errors found in Group map: %s", String.join(", ", groupErrors)));
      }

      try {
        List<MsgApiUser> apiUsers = directory.getUsers(token, groupMapConfig);

        try {
          Boolean doNotOverrideMobileWithEmpty = model.get(CONFIG_KEY_DO_NOT_OVERRIDE_MOBILE_WITH_EMPTY, false);

          boolean removeMissingUsers = model.get(CONFIG_KEY_REMOVE_MISSING_USERS, true);
          SyncPlan plan = new SyncPlan(apiUsers, readRealmUsers(sessionFactory, realmId, model.getId()),
              parseDomains(model.get(CONFIG_KEY_ALLOW_UPDATE_UPN_DOMAINS)), removeMissingUsers);
          String refusal = plan.getRefusal(limit);
          if (refusal != null) {
            errorEvent = refusal;
            throw new IllegalStateException(refusal);
          }

          MsgApiUserResult result = importApiUsers(sessionFactory, realmId, model, plan, groupMapConfig,
              doNotOverrideMobileWithEmpty, removeMissingUsers);

          synchronizationResult = result.synchronizationResult;
          errors = result.errors;

          hasImportFinished = true;
        } catch (Exception e) {
          logger.errorf(e, "Error importing api users for federation provider '%s'!",
              model.getName());
          errors.add(
              String.format("Error importing api users for federation provider '%s'! Exception:<br/>%s",
                  model.getName(), getErrorMessage(e)));
          synchronizationResult.setFailed(1);
        }
      } catch (Exception e) {
        logger.errorf(e, "Error getting users for federation provider '%s'. Please check Microsoft Graph API Base Url!",
            model.getName());
        errors.add(String.format(
            "Error getting users for federation provider '%s'. Please check Microsoft Graph API Base Url! Exception:<br/>%s",
            model.getName(), getErrorMessage(e)));
        synchronizationResult.setFailed(1);
      }
    } catch (ConfigException e) {
      logger.errorf(e, "Configuration error for federation provider '%s': %s", model.getName(), e.getMessage());
      errors
          .add(String.format("Configuration error for federation provider '%s': %s", model.getName(), e.getMessage()));
      synchronizationResult.setFailed(1);
    } catch (Exception e) {
      logger.errorf(e,
          "Error getting token for federation provider '%s'. Please check Authority, client ID, secret and scope!",
          model.getName());
      errors.add(String.format(
          "Error getting token for federation provider '%s'. Please check Authority, client ID, secret and scope! Exception:<br/>%s",
          model.getName(), getErrorMessage(e)));
      synchronizationResult.setFailed(1);
    } finally {
      session.close();
    }

    // adoreal: upstream mailed its own address; the address is now configuration and empty means no mail.
    String syncErrorEmail = model.get(CONFIG_KEY_SYNC_ERROR_EMAIL, "");
    boolean mailErrors = syncErrorEmail != null && !syncErrorEmail.isBlank();

    if (hasImportFinished) {
      adminEventLogger.log(String.format("user-storage/%s/sync-finished", model.getName()), synchronizationResult);

      if (synchronizationResult.getFailed() > 0 && mailErrors) {
        try {
          String body = String.format(
              "Error during user synchronization for federation provider '%s' in realm: '%s'. %s users failed syncing. Errors:<br/><br/>%s",
              model.getName(), realm.getName(), synchronizationResult.getFailed(), String.join("<br/><br/>", errors));

          emailSenderProvider.send(realm.getSmtpConfig(), syncErrorEmail, "Error in user sync", body, body);
        } catch (EmailException ex) {
          logger.errorf(ex, "Failed to send email");
        }
      }
    } else {
      adminEventLogger.log(String.format("user-storage/%s/sync-error", model.getName()), errorEvent);

      if (mailErrors) try {
        String body = String.format(
            "Error during user synchronization for federation provider '%s' in realm: '%s'. Errors:<br/><br/>%s",
            model.getName(), realm.getName(), String.join("<br/><br/>", errors));

        emailSenderProvider.send(realm.getSmtpConfig(), syncErrorEmail, "Error in user sync", body, body);
      } catch (EmailException ex) {
        logger.errorf(ex, "Failed to send email");
      }
    }

    return synchronizationResult;
  }

  class GroupMapConfig {
    private Map<String, GroupModel> groupMap = new HashMap<>();

    private List<GroupModel> groupsForUsersNotInMappedGroups = new ArrayList<>();

    private List<String> errors = new ArrayList<>();

    private List<String> criticalErrors = new ArrayList<>();

    public Map<String, GroupModel> getGroupMap() {
      return groupMap;
    }

    public List<GroupModel> getGroupsForUsersNotInMappedGroups() {
      return groupsForUsersNotInMappedGroups;
    }

    public List<String> getErrors() {
      return errors;
    }

    public List<String> getCriticalErrors() {
      return criticalErrors;
    }

    public void setProperties(GroupMapConfig groupMapConfig) {
      groupMap = groupMapConfig.groupMap;
      groupsForUsersNotInMappedGroups = groupMapConfig.groupsForUsersNotInMappedGroups;
      errors = groupMapConfig.errors;
      criticalErrors = groupMapConfig.criticalErrors;
    }
  }

  private GroupMapConfig getGroupMapConfig(KeycloakSessionFactory sessionFactory, final String realmId,
      ComponentModel config) {
    final GroupMapConfig groupMapConfig = new GroupMapConfig();
    KeycloakModelUtils.runJobInTransaction(sessionFactory, session -> {
      RealmModel realm = session.realms().getRealm(realmId);
      groupMapConfig.setProperties(getGroupMapConfig(session, realm, config));
    });
    return groupMapConfig;
  }

  private GroupMapConfig getGroupMapConfig(KeycloakSession session, RealmModel realm, ComponentModel config) {
    GroupMapConfig groupMapConfig = new GroupMapConfig();
    Map<String, GroupModel> groupMap = groupMapConfig.groupMap;
    List<GroupModel> groupsForUsersNotInMappedGroups = groupMapConfig.groupsForUsersNotInMappedGroups;
    List<String> errors = groupMapConfig.errors;
    List<String> criticalErrors = groupMapConfig.criticalErrors;

    if (config.contains(CONFIG_KEY_GROUP_MAP)) {
      String json = config.get(CONFIG_KEY_GROUP_MAP);

      try {
        Map<String, Object> jsonMap = new JSONObject(json).toMap();
        jsonMap.forEach((k, v) -> {
          try {
            GroupModel kcGroup = KeycloakModelUtils.findGroupByPath(session, realm, v.toString());
            if (kcGroup != null) {
              groupMap.put(k, kcGroup);
            } else {
              String errorMessage = String.format("Keycloak group '%s' not found.", v);
              logger.error(errorMessage);
              errors.add(errorMessage);
            }
          } catch (Exception e) {
            String errorMessage = String.format("Error getting Keycloak group '%s'. '%s'", v, e.getMessage());
            logger.error(errorMessage, e);
            criticalErrors.add(errorMessage);
          }
        });
      } catch (JSONException e) {
        String errorMessage = String.format("Error in group map JSON '%s'. '%s'", json, e.getMessage());
        logger.error(errorMessage, e);
        criticalErrors.add(errorMessage);
      }
    }

    if (config.contains(CONFIG_KEY_GROUPS_FOR_USERS_NOT_IN_MAPPED_GROUPS)
        && config.contains(CONFIG_KEY_IMPORT_USERS_NOT_IN_MAPPED_GROUPS)) {
      Arrays.stream(config.get(CONFIG_KEY_GROUPS_FOR_USERS_NOT_IN_MAPPED_GROUPS).split(",")).map(String::trim)
          .forEach(g -> {
            try {
              GroupModel kcGroup = KeycloakModelUtils.findGroupByPath(session, realm, g);
              if (kcGroup != null) {
                groupsForUsersNotInMappedGroups.add(kcGroup);
              } else {
                String errorMessage = String.format("Keycloak group '%s' not found.", g);
                logger.error(errorMessage);
                errors.add(errorMessage);
              }
            } catch (Exception e) {
              String errorMessage = String.format("Error getting Keycloak group '%s'. '%s'", g, e.getMessage());
              logger.error(errorMessage, e);
              criticalErrors.add(errorMessage);
            }
          });
    }

    return groupMapConfig;
  }

  /**
   * Reads every user in one transaction. The local storage is asked directly, because session.users() answers a
   * failed read with an empty stream, and the sync has to stop on one.
   */
  private static List<RealmUser> readRealmUsers(KeycloakSessionFactory sessionFactory, String realmId, String fedId) {
    return KeycloakModelUtils.runJobInTransactionWithResult(sessionFactory, (KeycloakSession session) -> {
      RealmModel realm = session.realms().getRealm(realmId);
      session.getContext().setRealm(realm);
      return UserStoragePrivateUtil.userLocalStorage(session)
          .searchForUserStream(realm, Map.of(UserModel.INCLUDE_SERVICE_ACCOUNT, "false"), null, null)
          .map(u -> new RealmUser(u.getId(), u.getUsername(), u.getEmail(), u.getFirstAttribute(ATTRIBUTE_OBJECT_ID),
              u.isEnabled(), fedId.equals(u.getFederationLink()),
              !Strings.isNullOrEmpty(u.getFederationLink()) && !fedId.equals(u.getFederationLink())))
          .collect(Collectors.toList());
    });
  }

  private MsgApiUserResult importApiUsers(KeycloakSessionFactory sessionFactory, final String realmId,
      final ComponentModel fedModel, SyncPlan plan, GroupMapConfig groupMapConfig,
      Boolean doNotOverrideMobileWithEmpty, boolean removeMissingUsers) {
    final List<String> errors = new ArrayList<>();

    final MsgSynchronizationResult syncResult = new MsgSynchronizationResult();

    final List<RealmUser> leavers = new ArrayList<>(plan.missing);
    leavers.addAll(plan.accountOff);
    for (final RealmUser user : leavers) {
      try {
        if (removeMissingUsers && !plan.accountOff.contains(user)) {
          KeycloakModelUtils.runJobInTransaction(sessionFactory, (KeycloakSession session) -> {
            RealmModel realm = session.realms().getRealm(realmId);
            session.getContext().setRealm(realm);
            UserModel leaver = session.users().getUserById(realm, user.id());
            if (leaver != null) {
              session.users().removeUser(realm, leaver);
            }
          });
          syncResult.increaseRemoved();
        } else if (disableUser(sessionFactory, realmId, user.id())) {
          syncResult.increaseUpdated();
        }
      } catch (Exception e) {
        logger.errorf(e,
            "Error removing non existing user with username '%s' in federation provider '%s'",
            user.username(), fedModel.getName());
        errors.add(String.format(
            "Error removing non existing user with username '%s' in federation provider '%s'. Exception:<br/>%s",
            user.username(), fedModel.getName(), getErrorMessage(e)));
        syncResult.increaseFailed();
      }
    }

    for (final SyncPlan.Match match : plan.matches) {
      importMatch(sessionFactory, realmId, fedModel, match, groupMapConfig, doNotOverrideMobileWithEmpty, syncResult,
          errors);
    }

    syncResult.setFetched(plan.fetched);
    try {
      syncResult.setLinkedUsersWithoutObjectId((int) readRealmUsers(sessionFactory, realmId, fedModel.getId()).stream()
          .filter(u -> u.linked() && !SyncPlan.hasId(u)).count());
    } catch (Exception e) {
      // Every write is done, so the sync is finished. The event gives the number as unknown.
      logger.errorf(e, "Cannot count the linked users without an object id for federation provider '%s'",
          fedModel.getName());
    }

    return new MsgApiUserResult(syncResult, errors);
  }

  /**
   * Does what the plan says for one person. A user of the realm is changed in three transactions: the disable, then
   * the link, the object id and the groups, then the rest. A name or an email that another user has makes the last
   * one fail, also at its commit, and the others stay. A new user is written in one transaction or not at all.
   */
  private void importMatch(KeycloakSessionFactory sessionFactory, String realmId, ComponentModel fedModel,
      SyncPlan.Match match, GroupMapConfig groupMapConfig, boolean doNotOverrideMobileWithEmpty,
      SynchronizationResult syncResult, List<String> errors) {
    final MsgApiUser apiUser = match.person();
    final RealmUser user = match.user();

    if (match.refusal() != null) {
      String message = String.format("User with userPrincipalName '%s' is not imported by federation provider '%s': %s",
          apiUser.getUserPrincipalName(), fedModel.getName(), match.refusal());
      logger.warn(message);
      errors.add(message);
      syncResult.increaseFailed();
      return;
    }

    boolean changed = false;
    try {
      if (user != null && !apiUser.getAccountEnabled()) {
        changed = disableUser(sessionFactory, realmId, user.id());
      }
      changed |= writeUser(sessionFactory, realmId, match, u -> linkUser(u, apiUser, fedModel, groupMapConfig)
          | (user == null && updateUser(u, apiUser, doNotOverrideMobileWithEmpty)));
      if (user == null) {
        syncResult.increaseAdded();
      } else {
        changed |= writeUser(sessionFactory, realmId, match,
            u -> updateUser(u, apiUser, doNotOverrideMobileWithEmpty));
      }
    } catch (Exception e) {
      logger.errorf(e, "Failed during import of user '%s' from Microsoft Graph API",
          apiUser.getUserPrincipalName());

      errors.add(String.format(
          "Failed during import of user '%s' from Microsoft Graph API. Exception:<br/>%s",
          apiUser.getUserPrincipalName(), getErrorMessage(e)));
      syncResult.increaseFailed();
    }

    if (user != null && changed) {
      syncResult.increaseUpdated();
    }
  }

  /** Runs one write in a transaction, on the user that the plan gives or on a new one. Says if it changed the user. */
  private static boolean writeUser(KeycloakSessionFactory sessionFactory, String realmId, SyncPlan.Match match,
      Predicate<UserModel> write) {
    return KeycloakModelUtils.runJobInTransactionWithResult(sessionFactory, (KeycloakSession session) -> {
      RealmModel realm = session.realms().getRealm(realmId);
      session.getContext().setRealm(realm);
      UserModel user = match.user() == null ? session.users().addUser(realm, match.person().getMail())
          : session.users().getUserById(realm, match.user().id());
      if (user == null) {
        throw new IllegalStateException("The user was removed during the synchronization");
      }
      return write.test(user);
    });
  }

  private static boolean linkUser(UserModel user, MsgApiUser apiUser, ComponentModel fedModel,
      GroupMapConfig groupMapConfig) {
    boolean linked = fedModel.getId().equals(user.getFederationLink())
        && apiUser.getId().equalsIgnoreCase(user.getFirstAttribute(ATTRIBUTE_OBJECT_ID));
    if (!linked) {
      user.setFederationLink(fedModel.getId());
      user.setSingleAttribute(ATTRIBUTE_OBJECT_ID, apiUser.getId());
      // updateUser writes nothing when the user equals the person, so the email is marked here.
      if (apiUser.getMail().equalsIgnoreCase(user.getEmail())) {
        user.setEmailVerified(true);
      }
    }
    return updateGroups(user, apiUser, groupMapConfig, fedModel.get(CONFIG_KEY_ONLY_USE_GROUPS_IN_GROUP_MAP, false))
        || !linked;
  }

  private static boolean updateUser(UserModel user, MsgApiUser apiUser, boolean doNotOverrideMobileWithEmpty) {
    if (apiUserEqualsLocalUser(apiUser, user, doNotOverrideMobileWithEmpty)) {
      return false;
    }
    // The username follows the email, so an old address never leads to this user.
    user.setUsername(apiUser.getMail());
    user.setEmail(apiUser.getMail());
    user.setEmailVerified(true);
    user.setFirstName(apiUser.getGivenName());
    user.setLastName(apiUser.getSurname());
    String mobilePhone = apiUser.getMobilePhone();
    if (!Strings.isNullOrEmpty(mobilePhone) || !doNotOverrideMobileWithEmpty) {
      user.setSingleAttribute("mobile", mobilePhone);
    }
    user.setEnabled(apiUser.getAccountEnabled());
    return true;
  }

  private static boolean updateGroups(UserModel importedUser, MsgApiUser apiUser, GroupMapConfig groupMapConfig,
      boolean onlyUseGroupsInGroupMap) {
    final Map<String, GroupModel> groupMap = groupMapConfig.groupMap;
    final List<GroupModel> groupsForUsersNotInMappedGroups = groupMapConfig.groupsForUsersNotInMappedGroups;
    final Set<String> apiUserGroups = apiUser.getGroups();

    boolean groupsChanged = false;

    HashSet<String> groupIds = new HashSet<>();

    HashSet<String> groupMapGroupIds = new HashSet<>();

    if (groupMap != null && !groupMap.isEmpty()) {
      for (GroupModel group : groupMap.values()) {
        groupMapGroupIds.add(group.getId());
      }

      for (GroupModel g : groupsForUsersNotInMappedGroups) {
        groupMapGroupIds.add(g.getId());
      }
    }

    if (groupMap != null && !groupMap.isEmpty() && apiUserGroups != null && !apiUserGroups.isEmpty()) {
      for (String apiUserGroup : apiUserGroups) {
        if (groupMap.containsKey(apiUserGroup)) {
          GroupModel kcGroup = groupMap.get(apiUserGroup);
          groupIds.add(kcGroup.getId());
          if (!importedUser.isMemberOf(kcGroup)) {
            groupsChanged = true;
            importedUser.joinGroup(kcGroup);
          }
        }
      }
      List<GroupModel> groupsToLeave = importedUser.getGroupsStream().filter(g -> {
        if (onlyUseGroupsInGroupMap) {
          return groupMapGroupIds.contains(g.getId()) && !groupIds.contains(g.getId());
        } else {
          return !groupIds.contains(g.getId());
        }
      }).collect(Collectors.toList());

      if (!groupsToLeave.isEmpty()) {
        groupsChanged = true;
        groupsToLeave.forEach(importedUser::leaveGroup);
      }
    } else {
      if ((apiUserGroups == null || apiUserGroups.isEmpty())
          && !groupsForUsersNotInMappedGroups.isEmpty()) {
        for (GroupModel g : groupsForUsersNotInMappedGroups) {
          groupIds.add(g.getId());
          if (!importedUser.isMemberOf(g)) {
            groupsChanged = true;
            importedUser.joinGroup(g);
          }
        }
        List<GroupModel> groupsToLeave = importedUser.getGroupsStream().filter(g -> {
          if (onlyUseGroupsInGroupMap) {
            return groupMapGroupIds.contains(g.getId()) && !groupIds.contains(g.getId());
          } else {
            return !groupIds.contains(g.getId());
          }
        }).collect(Collectors.toList());

        if (!groupsToLeave.isEmpty()) {
          groupsChanged = true;
          groupsToLeave.forEach(importedUser::leaveGroup);
        }
      } else {
        List<GroupModel> groupsToLeave = importedUser.getGroupsStream().filter(g -> {
          if (onlyUseGroupsInGroupMap) {
            return groupMapGroupIds.contains(g.getId());
          } else {
            return true;
          }
        }).collect(Collectors.toList());

        if (!groupsToLeave.isEmpty()) {
          groupsChanged = true;
          groupsToLeave.forEach(importedUser::leaveGroup);
        }
      }
    }

    return groupsChanged;
  }

  /** adoreal: a leaver keeps their user, groups and history; they just cannot sign in any more. */
  private static boolean disableUser(KeycloakSessionFactory sessionFactory, String realmId, String userId) {
    return KeycloakModelUtils.runJobInTransactionWithResult(sessionFactory, (KeycloakSession session) -> {
      RealmModel realm = session.realms().getRealm(realmId);
      session.getContext().setRealm(realm);
      UserModel leaver = session.users().getUserById(realm, userId);
      if (leaver == null || !leaver.isEnabled()) {
        return false;
      }
      leaver.setEnabled(false);
      session.sessions().removeUserSessions(realm, leaver);
      return true;
    });
  }

  private static boolean apiUserEqualsLocalUser(MsgApiUser apiUser, UserModel localUser,
      boolean doNotOverrideMobileWithEmpty) {
    return apiUser.getMail().equalsIgnoreCase(localUser.getUsername()) &&
        apiUser.getMail().equalsIgnoreCase(localUser.getEmail()) &&
        equalText(apiUser.getGivenName(), localUser.getFirstName()) &&
        equalText(apiUser.getSurname(), localUser.getLastName()) &&
        (equalText(apiUser.getMobilePhone(), localUser.getFirstAttribute("mobile"))
            || doNotOverrideMobileWithEmpty && Strings.isNullOrEmpty(apiUser.getMobilePhone())) &&
        apiUser.getAccountEnabled() == localUser.isEnabled();
  }

  /** The directory gives an empty text where the realm can hold no value, and that is no change. */
  private static boolean equalText(String directoryValue, String realmValue) {
    return Strings.nullToEmpty(directoryValue).equals(Strings.nullToEmpty(realmValue));
  }

  private static String getMsgApiToken(String authority, String clientId, String secret, String scope,
      boolean validateAuthority)
      throws Exception {
    ConfidentialClientApplication app = ConfidentialClientApplication.builder(clientId,
        ClientCredentialFactory.createFromSecret(secret)).authority(authority)
        .validateAuthority(validateAuthority).instanceDiscovery(validateAuthority).build();

    ClientCredentialParameters clientCredentialParam = ClientCredentialParameters.builder(
        Collections.singleton(scope))
        .build();

    CompletableFuture<IAuthenticationResult> future = app.acquireToken(clientCredentialParam);
    IAuthenticationResult result = future.get();

    return result.accessToken();
  }

  private static JSONObject callMsgGetEndpoint(URL endpointUrl, String token) throws IOException {
    URLConnection con = endpointUrl.openConnection();
    HttpURLConnection http = (HttpURLConnection) con;
    http.setRequestMethod("GET");
    http.setRequestProperty("Authorization", String.format("Bearer %s", token));
    http.setRequestProperty("Accept", "application/json");
    http.setDoOutput(true);

    try (InputStream inputStream = http.getInputStream()) {
      String text = new BufferedReader(
          new InputStreamReader(inputStream, StandardCharsets.UTF_8))
          .lines()
          .collect(Collectors.joining("\n"));
      return new JSONObject(text);
    }
  }

  static List<JSONObject> fetchAllEntitiesFromMsgGetEndpoint(URL endpointUrl, String token)
      throws Exception {
    List<JSONObject> odataObjects = new ArrayList<>();
    URL odataNextLink = endpointUrl;

    do {
      JSONObject odataJsonObject = callMsgGetEndpoint(odataNextLink, token);
      JSONArray odataJsonArray = odataJsonObject.getJSONArray("value");
      odataObjects.addAll(IntStream.range(0, odataJsonArray.length()).mapToObj(odataJsonArray::getJSONObject)
          .collect(Collectors.toList()));
      if (odataJsonObject.has("@odata.nextLink")) {
        // A broken link throws: the part that was read is not an answer.
        odataNextLink = new URL(odataJsonObject.getString("@odata.nextLink"));
      } else {
        odataNextLink = null;
      }
    } while (odataNextLink != null);

    return odataObjects;
  }

  private static Map<String, String> getMsgApiGroupIdsAndMapKeys(String msgBaseUrl, String token,
      Map<String, GroupModel> groupMap) throws Exception {
    URI baseUri = new URI(msgBaseUrl);

    Set<String> groupMapKeySet = groupMap.keySet();

    Set<String> groupMapUUIDSet = groupMapKeySet.stream().filter(k -> {
      try {
        UUID.fromString(k);
        return true;
      } catch (Exception e) {
        return false;
      }
    }).collect(Collectors.toSet());

    Set<String> groupMapDisplayNameSet = new HashSet<>(groupMapKeySet);
    groupMapDisplayNameSet.removeAll(groupMapUUIDSet);

    Map<String, String> groupIdsAndMapKeys = new HashMap<>();

    if (!groupMapUUIDSet.isEmpty()) {
      groupIdsAndMapKeys.putAll(groupMapUUIDSet.stream().collect(Collectors.toMap(k -> k, k -> k)));
    }

    if (!groupMapDisplayNameSet.isEmpty()) {
      // We split the groupMapDisplayNameSet into chunks of 15 groups to avoid hitting
      // the max filters of 15 for the $filter query in the Microsoft Graph API
      // See:
      // https://learn.microsoft.com/en-us/graph/filter-query-parameter?tabs=http#operators-and-functions-supported-in-filter-expressions
      int chunkSize = 15;
      int arraySize = (int) Math.ceil(groupMapDisplayNameSet.size() / (double) chunkSize);
      List<Set<String>> groupMapDisplayNameChunks = new ArrayList<>(arraySize);
      String[] groupMapDisplayNameArray = groupMapDisplayNameSet.toArray(new String[0]);

      for (int i = 0; i < groupMapDisplayNameArray.length; i += chunkSize) {
        String[] groupArray = Arrays.copyOfRange(groupMapDisplayNameArray, i,
            Math.min(groupMapDisplayNameArray.length, i + chunkSize));
        Set<String> setToAdd = new HashSet<>(Arrays.asList(groupArray));
        groupMapDisplayNameChunks.add(setToAdd);
      }

      for (Set<String> subSet : groupMapDisplayNameChunks) {
        String displayNameFilter = URLEncoder
            .encode(
                String.format("displayName in (%s)",
                    String.join(",",
                        subSet.stream().map(k -> String.format("'%s'", k)).collect(Collectors.toList()))),
                StandardCharsets.UTF_8.name());

        URL groupsUrl = baseUri
            .resolve(String.format("./groups?$top=999&$select=id,displayName&$filter=%s", displayNameFilter))
            .toURL();

        List<JSONObject> groups = fetchAllEntitiesFromMsgGetEndpoint(groupsUrl, token);

        groupIdsAndMapKeys
            .putAll(groups.stream().collect(Collectors.toMap(o -> o.getString("id"), o -> o.getString("displayName"))));
      }
    }

    // Without this, the members of a renamed or deleted group look like people who left.
    groupMapDisplayNameSet.removeAll(groupIdsAndMapKeys.values());
    if (!groupMapDisplayNameSet.isEmpty()) {
      throw new IllegalStateException("The directory does not return the mapped groups " + groupMapDisplayNameSet);
    }

    return groupIdsAndMapKeys;
  }

  /** Every row of the answer: the members of each mapped group first, then all users. A person can have more rows. */
  static List<MsgApiUser> getMsgApiUsers(String msgBaseUrl, String token, GroupMapConfig groupMapConfig,
      boolean importUsersNotInMappedGroups, List<String> importUpnDomains)
      throws Exception {
    final Map<String, GroupModel> groupMap = groupMapConfig.groupMap;
    final List<MsgApiUser> rows = new ArrayList<>();

    URI baseUri = new URI(msgBaseUrl);

    if (groupMap != null && !groupMap.isEmpty()) {
      Map<String, String> groupIdsAndMapKeys = getMsgApiGroupIdsAndMapKeys(msgBaseUrl, token, groupMap);

      groupIdsAndMapKeys.forEach((groupId, groupMapKey) -> {
        try {
          URL transitiveMembersUrl = baseUri.resolve(String.format(
              "./groups/%s/transitiveMembers?$top=999&$select=%s", groupId, GRAPH_USER_FIELDS)).toURL();

          fetchAllEntitiesFromMsgGetEndpoint(transitiveMembersUrl, token).stream()
              .filter(o -> o.getString("@odata.type").equals("#microsoft.graph.user") && isListed(o, importUpnDomains))
              .map(MsgApiUserStorageProviderFactory::toMsgApiUser).forEach(user -> {
                user.addGroup(groupMapKey);
                rows.add(user);
              });
        } catch (Exception e) {
          throw new RuntimeException(e);
        }
      });
    }

    if (importUsersNotInMappedGroups) {
      URL usersUrl = baseUri
          .resolve("./users?$top=999&$select=" + GRAPH_USER_FIELDS)
          .toURL();

      fetchAllEntitiesFromMsgGetEndpoint(usersUrl, token).stream().filter(o -> isListed(o, importUpnDomains))
          .map(MsgApiUserStorageProviderFactory::toMsgApiUser).forEach(rows::add);
    }

    return rows;
  }

  /** A row with an id and no sign-in name is never imported. It is kept, because its user is not a leaver. */
  private static boolean isListed(JSONObject user, List<String> importUpnDomains) {
    return user.optString("userPrincipalName").isEmpty() ? !user.optString("id").isEmpty()
        : isImportable(user, importUpnDomains);
  }

  /** Throws when a person who can be imported has no accountEnabled: the answer does not say who may sign in. */
  private static MsgApiUser toMsgApiUser(JSONObject user) {
    String userPrincipalName = user.optString("userPrincipalName");
    return new MsgApiUser(user.optString("id"), userPrincipalName, user.optString("mail"), user.optString("givenName"),
        user.optString("surname"), user.optString("mobilePhone"),
        userPrincipalName.isEmpty() ? user.optBoolean("accountEnabled", true) : user.getBoolean("accountEnabled"));
  }

  /** adoreal: comma separated config value to a lower-case list; null or blank gives an empty list. */
  static List<String> parseDomains(String commaSeparated) {
    if (commaSeparated == null || commaSeparated.isBlank()) {
      return Collections.emptyList();
    }
    return Arrays.stream(commaSeparated.split(",")).map(String::trim).filter(d -> !d.isEmpty())
        .map(String::toLowerCase).collect(Collectors.toList());
  }

  /**
   * adoreal: whether a Graph user row is imported. Upstream imports every row with a mail. With domains set,
   * only Member accounts (never guests) whose userPrincipalName or mail is on one of the domains are imported.
   */
  static boolean isImportable(JSONObject user, List<String> importUpnDomains) {
    String mail = user.optString("mail", "");
    if (mail.isEmpty()) {
      return false;
    }
    if (importUpnDomains == null || importUpnDomains.isEmpty()) {
      return true;
    }
    if (!"Member".equals(user.optString("userType", "Member"))) {
      return false;
    }
    String upn = user.optString("userPrincipalName", "").toLowerCase();
    String lowerMail = mail.toLowerCase();
    return importUpnDomains.stream().anyMatch(d -> upn.endsWith("@" + d) || lowerMail.endsWith("@" + d));
  }

  private String getErrorMessage(Throwable e) {
    String errorMessage = e.getMessage();
    Throwable cause = e.getCause();

    if (cause != null) {
      errorMessage += "<br/>Caused by: " + getErrorMessage(cause);
    }

    return errorMessage;
  }
}
