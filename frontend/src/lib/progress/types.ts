export interface Beat { deltaSeconds: number; position: number; duration?: number }
export interface ItemProgress { itemId: string; completed: boolean; position: number }
export interface Counts { done: number; total: number; percent: number }
export interface CourseProgress { tracked: boolean; course: Counts; sections: Array<{ sectionId: string; counts: Counts }>; items: ItemProgress[] }
export interface ParticipantProgress { userId: string; done: number; total: number; percent: number }
