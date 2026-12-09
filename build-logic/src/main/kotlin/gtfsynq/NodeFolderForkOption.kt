package gtfsynq

import org.gradle.api.Action
import org.gradle.process.JavaForkOptions

/**
 * Sets Flow's node folder on a forked Quarkus build worker.
 *
 * Quarkus keeps the actions given to `quarkus.buildForkOptions(...)` in task
 * state. A Kotlin lambda written in a build script captures the script object,
 * which the configuration cache refuses to serialize, so the value is held in a
 * plain class instead.
 */
class NodeFolderForkOption(private val nodeFolder: String) :
    Action<JavaForkOptions> {

    override fun execute(options: JavaForkOptions) {
        options.systemProperty("vaadin.build.node-folder", nodeFolder)
    }
}
