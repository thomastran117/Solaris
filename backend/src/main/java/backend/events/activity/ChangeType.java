package backend.events.activity;

public enum ChangeType {
    CREATED,
    UPDATED,
    /** Only derived fields changed (stock, variants, images, promotions, vendor status). */
    REFRESHED,
    DELETED
}
