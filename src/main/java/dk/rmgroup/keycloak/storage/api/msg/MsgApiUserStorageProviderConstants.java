package dk.rmgroup.keycloak.storage.api.msg;

public final class MsgApiUserStorageProviderConstants {
    public static final String CONFIG_KEY_AUTHORITY = "authority";
    public static final String CONFIG_KEY_MSG_BASE_URL = "msgBaseUrl";
    public static final String CONFIG_KEY_CLIENT_ID = "clientId";
    public static final String CONFIG_KEY_SECRET = "secret";
    public static final String CONFIG_KEY_SCOPE = "scope";
    public static final String CONFIG_KEY_ALLOW_UPDATE_UPN_DOMAINS = "allowUpdateUpnDomains";
    public static final String CONFIG_KEY_GROUP_MAP = "groupMap";
    public static final String CONFIG_KEY_IMPORT_USERS_NOT_IN_MAPPED_GROUPS = "importUsersNotInMappedGroups";
    public static final String CONFIG_KEY_GROUPS_FOR_USERS_NOT_IN_MAPPED_GROUPS = "groupsForUsersNotInMappedGroups";
    public static final String CONFIG_DEFAULT_AUTHORITY = "https://login.microsoftonline.com/Enter_the_Tenant_Id_Here/";
    public static final String CONFIG_DEFAULT_MSG_URL = "https://graph.microsoft.com/v1.0/";
    public static final String CONFIG_DEFAULT_SCOPE = "https://graph.microsoft.com/.default";
    public static final String CONFIG_KEY_ONLY_USE_GROUPS_IN_GROUP_MAP = "onlyUseGroupsInGroupMap";
    public static final String CONFIG_KEY_DO_NOT_OVERRIDE_MOBILE_WITH_EMPTY = "doNotOverrideMobileWithEmpty";
    public static final String CONFIG_KEY_ENABLE_FULL_SYNC_WITH_SPECIFIC_TIME = "enableFullSyncWithSpecificTime";
    public static final String CONFIG_KEY_FULL_SYNC_SPECIFIC_TIME = "fullSyncSpecificTime";
    // adoreal fork (README "Adoreal fork"): each option defaults to upstream behaviour.
    public static final String CONFIG_KEY_REMOVE_MISSING_USERS = "removeMissingUsers";
    public static final String CONFIG_KEY_IMPORT_UPN_DOMAINS = "importUpnDomains";
    public static final String CONFIG_KEY_SYNC_ERROR_EMAIL = "syncErrorEmail";
    public static final String CONFIG_KEY_VALIDATE_AUTHORITY = "validateAuthority";
    public static final String CONFIG_KEY_DISABLE_LIMIT_PERCENT = "disableLimitPercent";
    public static final String CONFIG_KEY_DISABLE_LIMIT_FLOOR = "disableLimitFloor";
    /** The user attribute that holds the Microsoft object id. */
    public static final String ATTRIBUTE_OBJECT_ID = "microsoftObjectId";
}
