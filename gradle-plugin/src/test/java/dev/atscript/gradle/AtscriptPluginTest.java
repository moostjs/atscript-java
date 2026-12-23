package dev.atscript.gradle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The plugin in a project of its own, with a generator that makes one class of any model. */
class AtscriptPluginTest {
  private static final String GENERATOR =
      """
      const at = name => process.argv[process.argv.indexOf(name) + 1]
      const fs = require('node:fs'), path = require('node:path')
      const model = fs.readFileSync('src/main/atscript/a.as', 'utf8').trim()
      if (model === 'wrong') { console.error('a.as: this is wrong'); process.exit(1) }
      const dir = path.join(at('--out'), ...at('--package').split('.'))
      fs.mkdirSync(dir, { recursive: true })
      fs.writeFileSync(path.join(dir, 'Model.java'), `package ${at('--package')}; public class Model { public static final String TEXT = "${model}"; }`)
      fs.writeFileSync(path.join(at('--resources'), 'model.txt'), model)
      """;

  @TempDir Path dir;

  @BeforeEach
  void project() throws IOException {
    write("settings.gradle.kts", "rootProject.name = \"app\"");
    write(
        "build.gradle.kts",
        "plugins { java; id(\"dev.atscript\") }\natscript { packageName = \"com.acme\" }");
    write("src/main/atscript/a.as", "one");
    write("src/main/java/App.java", "class App { String text = com.acme.Model.TEXT; }");
    write("node_modules/@atscript/java/package.json", "{\"name\":\"@atscript/java\"}");
    write("node_modules/@atscript/java/dist/cli.js", GENERATOR);
  }

  private void write(String name, String text) throws IOException {
    Path file = dir.resolve(name);
    Files.createDirectories(file.getParent());
    Files.writeString(file, text);
  }

  private GradleRunner gradle(String... arguments) {
    return GradleRunner.create()
        .withProjectDir(dir.toFile())
        .withPluginClasspath()
        .withArguments(arguments);
  }

  private static TaskOutcome outcome(BuildResult result) {
    return result.task(":generateAtscript").getOutcome();
  }

  @Test
  void generatesWhatTheProjectIsCompiledWith() throws IOException {
    BuildResult first = gradle("classes", "--configuration-cache").build();
    assertEquals(TaskOutcome.SUCCESS, outcome(first));
    assertEquals("one", Files.readString(dir.resolve("build/resources/main/model.txt")));
    assertTrue(Files.exists(dir.resolve("build/classes/java/main/com/acme/Model.class")));

    assertEquals(
        TaskOutcome.UP_TO_DATE, outcome(gradle("classes", "--configuration-cache").build()));
    write("src/main/atscript/a.as", "two");
    assertEquals(TaskOutcome.SUCCESS, outcome(gradle("classes").build()));
    assertEquals("two", Files.readString(dir.resolve("build/resources/main/model.txt")));
    write("package.json", "{}");
    assertEquals(TaskOutcome.SUCCESS, outcome(gradle("classes").build()));
  }

  @Test
  void saysWhatIsWrong() throws IOException {
    write("src/main/atscript/a.as", "wrong");
    assertTrue(gradle("classes").buildAndFail().getOutput().contains("> a.as: this is wrong"));

    write("build.gradle.kts", "plugins { java; id(\"dev.atscript\") }");
    assertTrue(
        gradle("classes").buildAndFail().getOutput().contains("Say which Java package"));

    write(
        "build.gradle.kts",
        "plugins { java; id(\"dev.atscript\") }\n"
            + "atscript { packageName = \"com.acme\"; node = \"/no/node\" }");
    assertTrue(gradle("classes").buildAndFail().getOutput().contains("Node could not be started"));

    Files.delete(dir.resolve("node_modules/@atscript/java/dist/cli.js"));
    assertTrue(
        gradle("classes").buildAndFail().getOutput()
            .contains("npm install --save-dev @atscript/java"));
  }
}
