package dev.hossain.codematex.data.repository

import com.google.common.truth.Truth.assertThat
import dev.hossain.codematex.data.model.LessonBlock
import dev.hossain.codematex.data.repository.course.GoByExampleCourseContent
import dev.hossain.codematex.data.repository.course.GoCourseContent
import dev.hossain.codematex.data.repository.course.KotlinCourseContent
import dev.hossain.codematex.data.repository.course.KotlinTourBeginnerCourseContent
import dev.hossain.codematex.data.repository.course.KotlinTourIntermediateCourseContent
import dev.hossain.codematex.data.repository.course.PythonCourseContent
import dev.hossain.codematex.data.repository.course.RustByExampleCourseContent
import dev.hossain.codematex.data.repository.course.RustCourseContent
import dev.hossain.codematex.data.repository.course.SwiftCourseContent
import dev.hossain.codematex.data.repository.course.TypeScriptCourseContent
import org.junit.Test

class CourseContentTest {
    private val courses =
        listOf(
            KotlinCourseContent.course,
            KotlinTourBeginnerCourseContent.course,
            KotlinTourIntermediateCourseContent.course,
            PythonCourseContent.course,
            TypeScriptCourseContent.course,
            GoCourseContent.course,
            GoByExampleCourseContent.course,
            RustCourseContent.course,
            RustByExampleCourseContent.course,
            SwiftCourseContent.course,
        )

    @Test
    fun `bundled courses have unique stable IDs`() {
        assertThat(courses.map { it.id }).containsNoDuplicates()
    }

    @Test
    fun `bundled course structure has ordered IDs and valid relationships`() {
        val chapterIds = mutableSetOf<String>()
        val lessonIds = mutableSetOf<String>()

        courses.forEach { course ->
            assertThat(course.chapters).isNotEmpty()
            assertThat(isStrictlyIncreasing(course.chapters.map { it.order })).isTrue()

            course.chapters.forEach { chapter ->
                assertThat(chapter.courseId).isEqualTo(course.id)
                assertThat(chapterIds.add(chapter.id)).isTrue()
                assertThat(chapter.lessons).isNotEmpty()
                assertThat(isStrictlyIncreasing(chapter.lessons.map { it.order })).isTrue()

                chapter.lessons.forEach { lesson ->
                    assertThat(lesson.chapterId).isEqualTo(chapter.id)
                    assertThat(lessonIds.add(lesson.id)).isTrue()
                    assertThat(lesson.estimatedMinutes).isGreaterThan(0)
                    assertThat(lesson.blocks).isNotEmpty()

                    lesson.blocks.filterIsInstance<LessonBlock.Quiz>().forEach { quiz ->
                        assertThat(quiz.options).hasSize(4)
                        assertThat(quiz.answerIndex >= 0 && quiz.answerIndex < quiz.options.size).isTrue()
                        assertThat(quiz.question).isNotEmpty()
                        assertThat(quiz.explanation).isNotEmpty()
                    }
                }
            }
        }
    }

    @Test
    fun `python course has expected foundation coverage`() {
        val python = PythonCourseContent.course

        assertThat(python.language).isEqualTo("Python")
        assertThat(python.chapters).hasSize(8)
        assertThat(python.lessonCount).isEqualTo(24)
        assertThat(python.chapters.flatMap { it.lessons }.map { it.id })
            .containsExactly(
                "python-hello-world",
                "python-values-and-names",
                "python-strings-and-comments",
                "python-conditionals",
                "python-for-and-while",
                "python-match-and-loop-control",
                "python-lists-and-tuples",
                "python-dictionaries-and-sets",
                "python-comprehensions",
                "python-function-basics",
                "python-arguments-and-scope",
                "python-modules-and-packages",
                "python-exceptions",
                "python-file-paths",
                "python-json-and-data",
                "python-classes",
                "python-dataclasses",
                "python-iterators-generators",
                "python-type-hints",
                "python-context-managers",
                "python-testing-basics",
                "python-command-line",
                "python-http-basics",
                "python-asyncio",
            ).inOrder()
    }

    @Test
    fun `typescript course has expected foundation coverage`() {
        val typescript = TypeScriptCourseContent.course

        assertThat(typescript.language).isEqualTo("TypeScript")
        assertThat(typescript.chapters).hasSize(8)
        assertThat(typescript.lessonCount).isEqualTo(24)
        assertThat(typescript.chapters.flatMap { it.lessons }.map { it.id })
            .containsExactly(
                "typescript-first-program",
                "typescript-primitives-and-inference",
                "typescript-arrays-and-tuples",
                "typescript-object-shapes",
                "typescript-optional-readonly",
                "typescript-literal-types",
                "typescript-union-types",
                "typescript-narrowing",
                "typescript-discriminated-unions",
                "typescript-function-types",
                "typescript-generics-basics",
                "typescript-overloads",
                "typescript-generic-constraints",
                "typescript-keyof-and-indexed-access",
                "typescript-utility-types",
                "typescript-classes",
                "typescript-interfaces-and-implements",
                "typescript-modules",
                "typescript-conditional-types",
                "typescript-mapped-types",
                "typescript-template-literal-types",
                "typescript-strict-mode",
                "typescript-unknown-and-validation",
                "typescript-tsconfig",
            ).inOrder()
    }

    @Test
    fun `typescript quiz answers match the official type system concepts`() {
        val quizzes =
            TypeScriptCourseContent.course.chapters
                .flatMap { it.lessons }
                .flatMap { lesson -> lesson.blocks.filterIsInstance<LessonBlock.Quiz>() }

        assertThat(quizzes.map { it.question to it.answerIndex })
            .containsExactly(
                "What does TypeScript usually infer for const lessons = 24?" to 1,
                "What does the ? in bio?: string mean?" to 1,
                "What does typeof value === \"number\" help TypeScript do?" to 1,
                "Why use a type parameter in first<T>(values: T[]): T | undefined?" to 0,
                "What does K extends keyof T ensure in getProperty?" to 0,
                "What does a mapped type transform?" to 1,
                "Why is unknown safer than any for external data?" to 1,
            ).inOrder()
    }

    @Test
    fun `go course has expected foundation coverage`() {
        val go = GoCourseContent.course

        assertThat(go.language).isEqualTo("Go")
        assertThat(go.chapters).hasSize(8)
        assertThat(go.lessonCount).isEqualTo(24)
        assertThat(go.chapters.flatMap { it.lessons }.map { it.id })
            .containsExactly(
                "go-first-program",
                "go-variables-and-types",
                "go-strings-and-formatting",
                "go-if-and-switch",
                "go-for-and-range",
                "go-slices-and-maps",
                "go-function-basics",
                "go-multiple-results-and-errors",
                "go-methods-and-pointers",
                "go-structs",
                "go-interfaces",
                "go-composition-and-embedding",
                "go-packages-and-visibility",
                "go-error-wrapping",
                "go-tests-and-gofmt",
                "go-goroutines",
                "go-channels",
                "go-select-and-context",
                "go-json",
                "go-http-client",
                "go-file-paths",
                "go-generics",
                "go-table-tests",
                "go-package-design",
            ).inOrder()
    }

    @Test
    fun `go quiz answers match the language concepts`() {
        val quizzes =
            GoCourseContent.course.chapters
                .flatMap { it.lessons }
                .flatMap { lesson -> lesson.blocks.filterIsInstance<LessonBlock.Quiz>() }

        assertThat(quizzes.map { it.question to it.answerIndex })
            .containsExactly(
                "What does := do inside a function?" to 0,
                "What does range provide when iterating over a slice?" to 1,
                "What should a caller usually do before using a value returned with error?" to 1,
                "How does a Go type satisfy an interface?" to 1,
                "What does %w preserve when used with fmt.Errorf?" to 0,
                "What is a channel used for?" to 1,
                "What should HTTP client code do with response.Body?" to 1,
                "Why use t.Run in a table-driven test?" to 0,
            ).inOrder()
    }

    @Test
    fun `rust course has expected foundation coverage`() {
        val rust = RustCourseContent.course

        assertThat(rust.language).isEqualTo("Rust")
        assertThat(rust.chapters).hasSize(8)
        assertThat(rust.lessonCount).isEqualTo(24)
        assertThat(rust.chapters.flatMap { it.lessons }.map { it.id })
            .containsExactly(
                "rust-first-program",
                "rust-variables-and-mutability",
                "rust-scalar-and-compound-types",
                "rust-functions-and-expressions",
                "rust-if-and-loop",
                "rust-match-and-patterns",
                "rust-ownership-and-moves",
                "rust-references-and-borrowing",
                "rust-slices-and-strings",
                "rust-structs-and-methods",
                "rust-enums-and-option",
                "rust-pattern-destructuring",
                "rust-vectors-and-strings",
                "rust-hashmaps-and-iterating",
                "rust-result-and-question-mark",
                "rust-generic-functions",
                "rust-traits-and-impl",
                "rust-lifetimes",
                "rust-modules-and-visibility",
                "rust-iterators-and-closures",
                "rust-unit-tests",
                "rust-threads-and-move",
                "rust-channels-and-smart-pointers",
                "rust-cargo-and-package-design",
            ).inOrder()
    }

    @Test
    fun `rust quiz answers match the language concepts`() {
        val quizzes =
            RustCourseContent.course.chapters
                .flatMap { it.lessons }
                .flatMap { lesson -> lesson.blocks.filterIsInstance<LessonBlock.Quiz>() }

        assertThat(quizzes.map { it.question to it.answerIndex })
            .containsExactly(
                "What does adding mut to a Rust binding allow?" to 0,
                "What is special about an if expression in Rust?" to 0,
                "What normally happens when a String is assigned to another binding?" to 0,
                "What does Option<T> represent?" to 0,
                "What does ? do when a Result is Err?" to 0,
                "What does a Rust trait primarily define?" to 0,
                "When does a typical iterator adapter such as map run?" to 0,
                "What does a channel send between threads?" to 0,
            ).inOrder()
    }

    @Test
    fun `swift course has expected foundation coverage`() {
        val swift = SwiftCourseContent.course

        assertThat(swift.language).isEqualTo("Swift")
        assertThat(swift.chapters).hasSize(9)
        assertThat(swift.lessonCount).isEqualTo(25)
        assertThat(swift.chapters.flatMap { it.lessons }.map { it.id })
            .containsExactly(
                "swift-hello-world",
                "swift-variables-and-constants",
                "swift-types-and-interpolation",
                "swift-conditionals",
                "swift-switch-pattern-matching",
                "swift-loops-and-ranges",
                "swift-optionals-intro",
                "swift-nil-coalescing",
                "swift-guard-and-optional-chaining",
                "swift-arrays",
                "swift-sets",
                "swift-dictionaries",
                "swift-functions",
                "swift-closures",
                "swift-higher-order-functions",
                "swift-structures",
                "swift-classes",
                "swift-value-vs-reference",
                "swift-computed-properties",
                "swift-static-members",
                "swift-protocols",
                "swift-extensions",
                "swift-generics",
                "swift-error-handling",
                "swift-async-await",
            ).inOrder()
    }

    @Test
    fun `swift quiz answers match the language concepts`() {
        val quizzes =
            SwiftCourseContent.course.chapters
                .flatMap { it.lessons }
                .flatMap { lesson -> lesson.blocks.filterIsInstance<LessonBlock.Quiz>() }

        assertThat(quizzes.map { it.question to it.answerIndex })
            .containsExactly(
                "Which keyword declares an immutable constant in Swift?" to 0,
                "Do Swift switch cases require a 'break' statement to prevent fallthrough?" to 0,
                "What does an optional variable in Swift represent?" to 0,
                "What protocol must an element conform to in order to be stored in a Swift Set?" to 0,
                "What shorthand argument name represents the first parameter of a closure in Swift?" to 0,
                "What modifier is required on a struct method that modifies its own properties?" to 0,
                "Can a Swift struct conform to more than one protocol?" to 0,
                "Which keyword must precede an expression calling a throwing function in Swift?" to 0,
            ).inOrder()
    }

    @Test
    fun `rust by example course has expected 24 chapters and 196 lessons`() {
        val rbe = RustByExampleCourseContent.course

        assertThat(rbe.language).isEqualTo("Rust")
        assertThat(rbe.chapters).hasSize(24)
        assertThat(rbe.lessonCount).isEqualTo(196)
        assertThat(rbe.chapters.first().id).isEqualTo("rbe-hello-world")
        assertThat(rbe.chapters.last().id).isEqualTo("rbe-meta")
    }

    @Test
    fun `courses have expected playground runnable snippets count`() {
        val rustBlocks =
            RustCourseContent.course.chapters
                .flatMap { it.lessons }
                .flatMap { it.blocks }
                .filterIsInstance<LessonBlock.Code>()
        assertThat(rustBlocks).hasSize(24)
        assertThat(rustBlocks.count { it.isPlaygroundRunnable }).isEqualTo(24)

        val goBlocks =
            GoCourseContent.course.chapters
                .flatMap { it.lessons }
                .flatMap { it.blocks }
                .filterIsInstance<LessonBlock.Code>()
        assertThat(goBlocks).hasSize(24)
        assertThat(goBlocks.count { it.isPlaygroundRunnable }).isEqualTo(23)
        val goNonRunnable =
            GoCourseContent.course.chapters.flatMap { it.lessons }.first { lesson ->
                lesson.blocks.filterIsInstance<LessonBlock.Code>().any { !it.isPlaygroundRunnable }
            }
        assertThat(goNonRunnable.id).isEqualTo("go-http-client")

        val pythonBlocks =
            PythonCourseContent.course.chapters
                .flatMap { it.lessons }
                .flatMap { it.blocks }
                .filterIsInstance<LessonBlock.Code>()
        assertThat(pythonBlocks).hasSize(24)
        assertThat(pythonBlocks.count { it.isPlaygroundRunnable }).isEqualTo(21)
        val pythonNonRunnable =
            PythonCourseContent.course.chapters
                .flatMap { it.lessons }
                .filter { lesson ->
                    lesson.blocks.filterIsInstance<LessonBlock.Code>().any { !it.isPlaygroundRunnable }
                }.map { it.id }
        assertThat(pythonNonRunnable).containsExactly(
            "python-modules-and-packages",
            "python-command-line",
            "python-http-basics",
        )

        val kotlinBlocks =
            KotlinCourseContent.course.chapters
                .flatMap { it.lessons }
                .flatMap { it.blocks }
                .filterIsInstance<LessonBlock.Code>()
        assertThat(kotlinBlocks).hasSize(24)
        assertThat(kotlinBlocks.count { it.isPlaygroundRunnable }).isEqualTo(22)
        val kotlinNonRunnable =
            KotlinCourseContent.course.chapters
                .flatMap { it.lessons }
                .filter { lesson ->
                    lesson.blocks.filterIsInstance<LessonBlock.Code>().any { !it.isPlaygroundRunnable }
                }.map { it.id }
        assertThat(kotlinNonRunnable).containsExactly(
            "kotlin-coroutine-builders",
            "kotlin-flow-basics",
        )

        val rbeBlocks =
            RustByExampleCourseContent.course.chapters
                .flatMap { it.lessons }
                .flatMap { it.blocks }
                .filterIsInstance<LessonBlock.Code>()
        assertThat(rbeBlocks.count { it.isPlaygroundRunnable }).isGreaterThan(280)

        val gbeCourse = GoByExampleCourseContent.course
        assertThat(gbeCourse.chapters).hasSize(7)
        assertThat(gbeCourse.lessonCount).isEqualTo(85)
        val gbeBlocks =
            gbeCourse.chapters
                .flatMap { it.lessons }
                .flatMap { it.blocks }
                .filterIsInstance<LessonBlock.Code>()
        assertThat(gbeBlocks).hasSize(85)
        assertThat(gbeBlocks.count { it.isPlaygroundRunnable }).isEqualTo(83)
        val gbeNonRunnable =
            gbeCourse.chapters
                .flatMap { it.lessons }
                .filter { lesson ->
                    lesson.blocks.filterIsInstance<LessonBlock.Code>().any { !it.isPlaygroundRunnable }
                }.map { it.id }
        assertThat(gbeNonRunnable).containsExactly(
            "gbe-testing-and-benchmarking",
            "gbe-embed-directive",
        )

        val ktBegCourse = KotlinTourBeginnerCourseContent.course
        assertThat(ktBegCourse.chapters).hasSize(7)
        assertThat(ktBegCourse.lessonCount).isEqualTo(7)
        val ktBegBlocks =
            ktBegCourse.chapters
                .flatMap { it.lessons }
                .flatMap { it.blocks }
                .filterIsInstance<LessonBlock.Code>()
        assertThat(ktBegBlocks).hasSize(113)
        assertThat(ktBegBlocks.count { it.isPlaygroundRunnable }).isEqualTo(85)

        val ktIntCourse = KotlinTourIntermediateCourseContent.course
        assertThat(ktIntCourse.chapters).hasSize(9)
        assertThat(ktIntCourse.lessonCount).isEqualTo(9)
        val ktIntBlocks =
            ktIntCourse.chapters
                .flatMap { it.lessons }
                .flatMap { it.blocks }
                .filterIsInstance<LessonBlock.Code>()
        assertThat(ktIntBlocks).hasSize(154)
        assertThat(ktIntBlocks.count { it.isPlaygroundRunnable }).isEqualTo(80)
    }

    @Test
    fun `kotlin tour courses contain no leaked writerside or fence markers`() {
        val forbiddenMarkers =
            listOf(
                "//sampleStart",
                "//sampleEnd",
                "kotlin-runnable=",
                "style=\"note\"",
                "style=\"tip\"",
                "```",
            )
        val tourCourses =
            listOf(
                KotlinTourBeginnerCourseContent.course,
                KotlinTourIntermediateCourseContent.course,
            )

        tourCourses.forEach { course ->
            course.chapters.forEach { chapter ->
                chapter.lessons.forEach { lesson ->
                    lesson.blocks.forEach { block ->
                        val text =
                            when (block) {
                                is LessonBlock.Markdown -> block.content
                                is LessonBlock.Code -> block.code
                                else -> ""
                            }
                        forbiddenMarkers.forEach { marker ->
                            assertThat(text).doesNotContain(marker)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `imported official and community courses declare source attribution`() {
        val officialCourses =
            listOf(
                KotlinTourBeginnerCourseContent.course,
                KotlinTourIntermediateCourseContent.course,
                RustByExampleCourseContent.course,
            )
        officialCourses.forEach { course ->
            val source = course.source
            assertThat(source).isNotNull()
            assertThat(source!!.isOfficial).isTrue()
            assertThat(source.sourceUrl).startsWith("https://github.com/")
        }

        val goByExampleSource = GoByExampleCourseContent.course.source
        assertThat(goByExampleSource).isNotNull()
        assertThat(goByExampleSource!!.isOfficial).isFalse()
        assertThat(goByExampleSource.sourceUrl).isEqualTo("https://github.com/mmcgrana/gobyexample")

        val foundationsCourses =
            listOf(
                KotlinCourseContent.course,
                PythonCourseContent.course,
                TypeScriptCourseContent.course,
                GoCourseContent.course,
                RustCourseContent.course,
                SwiftCourseContent.course,
            )
        foundationsCourses.forEach { course ->
            assertThat(course.source).isNull()
        }
    }

    private fun <T : Comparable<T>> isStrictlyIncreasing(values: List<T>): Boolean =
        values.zipWithNext().all { (first, second) -> first < second }
}
