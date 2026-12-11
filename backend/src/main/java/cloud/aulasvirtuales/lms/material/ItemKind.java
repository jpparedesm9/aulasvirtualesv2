package cloud.aulasvirtuales.lms.material;

/**
 * Enum: ItemKind
 *
 * Section item type. PAGE is created from phase 3; VIDEO is YouTube or an uploaded video (S3 or the video service). FORUM,
 * ASSIGNMENT, QUIZ and SCORM are activities of their own modules.
 */
public enum ItemKind {
    PAGE, FILE, LINK, VIDEO, FORUM, ASSIGNMENT, QUIZ, SCORM;

    /**
     * Function: isActivity
     *
     * Activity: no page, file, link or video; its content lives in another module.
     */
    public boolean isActivity() { return this == FORUM || this == ASSIGNMENT || this == QUIZ || this == SCORM; }

    /**
     * Function: isGradable
     *
     * Activity with a grade in the grader (its module implements {@code grading.ActivityGradeSource}).
     */
    public boolean isGradable() { return this == ASSIGNMENT || this == QUIZ || this == SCORM; }
}
