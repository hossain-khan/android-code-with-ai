package dev.hossain.codematex.data.model

import androidx.compose.runtime.Immutable

@Immutable
data class CourseSource(
    val label: String,
    val sourceUrl: String,
    val isOfficial: Boolean,
)

@Immutable
data class LearningCourse(
    val id: String,
    val language: String,
    val title: String,
    val description: String,
    val version: Int,
    val chapters: List<LearningChapter>,
    val source: CourseSource? = null,
) {
    val lessonCount: Int
        get() = chapters.sumOf { it.lessons.size }

    val topic: CodingTopic
        get() =
            CodingTopic.entries.find {
                it.displayName.equals(language, ignoreCase = true) ||
                    it.stableId.equals(language, ignoreCase = true) ||
                    id.startsWith(it.stableId, ignoreCase = true)
            } ?: CodingTopic.KOTLIN
}

@Immutable
data class LearningChapter(
    val id: String,
    val courseId: String,
    val order: Int,
    val title: String,
    val description: String,
    val lessons: List<LearningLesson>,
)

@Immutable
data class LearningLesson(
    val id: String,
    val chapterId: String,
    val order: Int,
    val title: String,
    val summary: String,
    val estimatedMinutes: Int,
    val blocks: List<LessonBlock>,
)

sealed interface LessonBlock {
    data class Markdown(
        val content: String,
    ) : LessonBlock

    data class Code(
        val language: String,
        val code: String,
        /**
         * Whether [code] is a complete, self-contained program that can be compiled and
         * validated in isolation by the course-content CI checks. Set to `false` for
         * deliberate fragments (for example a `_test.go`-style snippet with no `main`
         * function) so the validator skips them instead of reporting a false failure.
         */
        val runnable: Boolean = true,
        /**
         * Optional URL to an external playground (e.g. https://play.rust-lang.org/) where
         * learners can experiment with or run this code snippet interactively online.
         */
        val playgroundUrl: String? = null,
        /**
         * Whether this snippet is verified to be runnable on the edge playground proxy.
         * When true, the playground "Run Code" button is shown to the user.
         */
        val isPlaygroundRunnable: Boolean = false,
    ) : LessonBlock

    data class Quiz(
        val question: String,
        val options: List<String>,
        val answerIndex: Int,
        val explanation: String,
    ) : LessonBlock
}

enum class LessonStatus {
    NOT_STARTED,
    IN_PROGRESS,
    COMPLETED,
}

@Immutable
data class LessonProgress(
    val lessonId: String,
    val courseId: String,
    val status: LessonStatus,
    val lastOpenedAt: Long,
)

@Immutable
data class CourseProgress(
    val courseId: String,
    val completedLessons: Int,
    val totalLessons: Int,
    val currentLessonId: String?,
    val completedLessonIds: Set<String> = emptySet(),
) {
    val completionPercent: Int
        get() = if (totalLessons == 0) 0 else (completedLessons * 100 / totalLessons)
}
