package dev.atscript.gradle;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.process.ExecOperations;
import org.gradle.process.ExecResult;

/** Runs the generator of {@code @atscript/java}. */
@CacheableTask
public abstract class GenerateAtscript extends DefaultTask {
  private static final String GENERATOR = "node_modules/@atscript/java/dist/cli.js";

  @Input
  @Optional
  public abstract Property<String> getPackageName();

  @InputFile
  @Optional
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract RegularFileProperty getConfig();

  @InputFiles
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract ConfigurableFileCollection getModels();

  @InputFiles
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract ConfigurableFileCollection getPackages();

  @InputFile
  @Optional
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract RegularFileProperty getGenerator();

  @Internal
  public abstract Property<String> getNode();

  @Internal
  public abstract DirectoryProperty getDirectory();

  @OutputDirectory
  public abstract DirectoryProperty getSources();

  @OutputDirectory
  public abstract DirectoryProperty getResources();

  @Inject
  protected abstract ExecOperations getExec();

  @TaskAction
  void generate() {
    if (!getPackageName().isPresent()) {
      throw new GradleException(
          "Say which Java package the classes get: atscript { packageName = \"com.acme.models\" }");
    }
    List<String> command = new ArrayList<>();
    command.add(getNode().get());
    command.add(generator().getPath());
    command.addAll(List.of("--package", getPackageName().get()));
    command.addAll(List.of("--out", getSources().get().getAsFile().getPath()));
    command.addAll(List.of("--resources", getResources().get().getAsFile().getPath()));
    if (getConfig().isPresent()) {
      command.addAll(List.of("--config", getConfig().get().getAsFile().getPath()));
    }
    ByteArrayOutputStream said = new ByteArrayOutputStream();
    ExecResult result;
    try {
      result =
          getExec()
              .exec(
                  run -> {
                    run.commandLine(command);
                    run.workingDir(getDirectory());
                    run.setErrorOutput(said);
                    run.setStandardOutput(said);
                    run.setIgnoreExitValue(true);
                  });
    } catch (RuntimeException e) {
      throw new GradleException(
          "Node could not be started as \"" + getNode().get()
              + "\". Install it, or say where it is: atscript { node = \"/path/to/node\" }",
          e);
    }
    String text = said.toString(StandardCharsets.UTF_8).strip();
    if (result.getExitValue() != 0) {
      throw new GradleException(text.isEmpty() ? "The Atscript generator failed" : text);
    }
    getLogger().info(text);
  }

  private File generator() {
    if (getGenerator().isPresent()) {
      return getGenerator().get().getAsFile();
    }
    File dir = getDirectory().get().getAsFile();
    for (File at = dir; at != null; at = at.getParentFile()) {
      File file = new File(at, GENERATOR);
      if (file.isFile()) {
        return file;
      }
    }
    throw new GradleException(
        "The package @atscript/java is not installed in " + dir
            + ". Run: npm install --save-dev @atscript/java");
  }
}
