package cloud.aulasvirtuales.lms.material;

/**
 * Enum: ItemBlock
 *
 * Fixed block of a unit (section) in which the item is shown (CHECK course_item_block_ck). Chosen by whoever creates or moves the item;
 * if not given, {@link #defaultFor(ItemKind)} applies.
 */
public enum ItemBlock {
    RESOURCES, ACTIVITIES, ASSESSMENT, PROJECT, LIVE;

    /**
     * Function: defaultFor
     *
     * Default block for an item kind: the quiz goes to ASSESSMENT; the SCORM package, although it is an activity, goes to RESOURCES
     * («Recursos de aprendizaje»); the other activities (FORUM, ASSIGNMENT) go to ACTIVITIES; everything else goes to RESOURCES.
     */
    public static ItemBlock defaultFor(ItemKind kind) {
        if (kind == ItemKind.QUIZ) return ASSESSMENT;
        if (kind == ItemKind.SCORM) return RESOURCES;
        return kind.isActivity() ? ACTIVITIES : RESOURCES;
    }
}
