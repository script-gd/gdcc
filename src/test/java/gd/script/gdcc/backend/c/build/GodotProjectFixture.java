package gd.script.gdcc.backend.c.build;

import gd.script.gdcc.enums.GodotVersion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

final class GodotProjectFixture {
    private GodotProjectFixture() {
    }

    static GodotGdextensionTestRunner.GodotRunResult runSingleNode(
            Path parent, GodotVersion target, CBuildResult build, String nodeName, String nodeType, String script
    ) throws IOException, InterruptedException {
        try (var runner = new GodotGdextensionTestRunner(create(parent))) {
            runner.prepareProject(new GodotGdextensionTestRunner.ProjectSetup(
                    build.artifacts(),
                    List.of(new GodotGdextensionTestRunner.SceneNodeSpec(nodeName, nodeType, ".", Map.of())),
                    new GodotGdextensionTestRunner.TestScriptSpec(script)
            ), target);
            return runner.runWithCompleteOutput(GodotGdextensionTestRunner.defaultRunOptions(true));
        }
    }

    static Path create(Path parent) throws IOException {
        var project = Files.createTempDirectory(parent, "godot-project-");
        // The checked-out project can contain generated extensions or scenes from another process.
        var fixture = Path.of("test_project");
        for (var name : List.of("project.godot", "root.gd", "root.gd.uid", "icon.svg", "icon.svg.import")) {
            var source = fixture.resolve(name);
            if (name.equals("project.godot") || name.equals("root.gd") || Files.isRegularFile(source)) {
                Files.copy(source, project.resolve(name));
            }
        }
        return project;
    }
}
