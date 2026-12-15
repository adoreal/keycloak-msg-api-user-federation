package dk.rmgroup.keycloak.storage.api.msg;

import org.keycloak.storage.user.SynchronizationResult;

public class MsgSynchronizationResult extends SynchronizationResult {
  private int fetched;
  private Integer linkedUsersWithoutObjectId;

  public int getFetched() {
    return fetched;
  }

  public void setFetched(int fetched) {
    this.fetched = fetched;
  }

  /** The number, or the text "unknown" when the users could not be read after the writes. */
  public Object getLinkedUsersWithoutObjectId() {
    return linkedUsersWithoutObjectId == null ? "unknown" : linkedUsersWithoutObjectId;
  }

  public void setLinkedUsersWithoutObjectId(int linkedUsersWithoutObjectId) {
    this.linkedUsersWithoutObjectId = linkedUsersWithoutObjectId;
  }

  @Override
  public String getStatus() {
    String status = super.getStatus();

    if (fetched > 0) {
      status = String.format("%d fetched users, ", fetched) + status;
    }

    return status;
  }
}
