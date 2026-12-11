import type { DesignDraft } from '@/lib/designer/types';

/**
 * File: describe-step.tsx
 *
 * The "Describe" step of the class designer. Provisional: Task 8 fills in the form; for now it only fixes the contract
 * the design page relies on.
 */

/** Interface: DescribeStepProps - What the design page hands to the "Describe" step. */
export interface DescribeStepProps {
  sectionId: string;
  draft: DesignDraft;
  /** Course page, where the step goes back to when the teacher leaves the designer. */
  courseHref: string;
  /** Called once the teacher asks for a plan and the brief is saved. */
  onProposed: () => void;
}

/**
 * Function: DescribeStep
 *
 * Provisional empty step (see the file comment).
 *
 * Returns:
 *
 *    Nothing rendered yet.
 */
export function DescribeStep(props: DescribeStepProps) {
  void props;
  return null;
}
