package dev.atscript.gradle;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;

/** Generates Java classes from Atscript models before the project is compiled. */
public class AtscriptPlugin implements Plugin<Project> {
  /** What says which versions of the packages are installed. */
  private static final List<String> PACKAGES =
      List.of(
          "package.json", "package-lock.json", "pnpm-lock.yaml", "yarn.lock", "bun.lock",
          "atscript.config.js", "atscript.config.mjs", "atscript.config.cjs", "atscript.config.ts",
          "atscript.config.mts", "atscript.config.cts");

  @Override
  public void apply(Project project) {
    File dir = project.getProjectDir();
    AtscriptExtension atscript =
        project.getExtensions().create("atscript", AtscriptExtension.class);
    atscript.getNode().convention("node");
    atscript
        .getModels()
        .convention(
            project.fileTree(
                dir,
                tree -> tree.include("**/*.as").exclude("**/node_modules/**", "build/**")));

    TaskProvider<GenerateAtscript> generate =
        project
            .getTasks()
            .register(
                "generateAtscript",
                GenerateAtscript.class,
                task -> {
                  task.setGroup("build");
                  task.setDescription("Generates Java classes from Atscript models.");
                  task.getPackageName().set(atscript.getPackageName());
                  task.getConfig().set(atscript.getConfig());
                  task.getModels().from(atscript.getModels());
                  task.getPackages().from(around(dir));
                  task.getNode().set(atscript.getNode());
                  task.getGenerator().set(atscript.getGenerator());
                  task.getDirectory().set(dir);
                  task.getSources()
                      .set(project.getLayout().getBuildDirectory().dir("generated/atscript/java"));
                  task.getResources()
                      .set(
                          project
                              .getLayout()
                              .getBuildDirectory()
                              .dir("generated/atscript/resources"));
                });

    project
        .getPlugins()
        .withType(
            JavaPlugin.class,
            java -> {
              SourceSet main =
                  project
                      .getExtensions()
                      .getByType(JavaPluginExtension.class)
                      .getSourceSets()
                      .getByName(SourceSet.MAIN_SOURCE_SET_NAME);
              main.getJava().srcDir(generate.flatMap(GenerateAtscript::getSources));
              main.getResources().srcDir(generate.flatMap(GenerateAtscript::getResources));
            });
  }

  /** The files of a project and the directories around it, as Node looks for packages. */
  private static List<File> around(File dir) {
    List<File> out = new ArrayList<>();
    for (File at = dir; at != null; at = at.getParentFile()) {
      for (String name : PACKAGES) {
        File file = new File(at, name);
        if (file.isFile()) {
          out.add(file);
        }
      }
    }
    return out;
  }
}
