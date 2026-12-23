package dev.atscript.maven;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.apache.maven.model.Resource;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.project.MavenProject;

/**
 * Runs the generator of {@code @atscript/java}, and compiles the project with the classes it makes.
 * (Its parameters are described in {@code META-INF/maven/plugin.xml}.)
 */
public class GenerateMojo extends AbstractMojo {
  private static final String GENERATOR = "node_modules/@atscript/java/dist/cli.js";

  private String packageName;
  private File config;
  private String node;
  private File generator;
  private File sources;
  private File resources;
  private MavenProject project;

  @Override
  public void execute() throws MojoExecutionException, MojoFailureException {
    List<String> command = new ArrayList<>();
    command.add(node);
    command.add(script().toString());
    command.addAll(List.of("--package", packageName));
    command.addAll(List.of("--out", sources.getPath()));
    command.addAll(List.of("--resources", resources.getPath()));
    if (config != null) {
      command.addAll(List.of("--config", config.getPath()));
    }
    run(command);
    project.addCompileSourceRoot(sources.getPath());
    Resource made = new Resource();
    made.setDirectory(resources.getPath());
    project.addResource(made);
  }

  private void run(List<String> command) throws MojoExecutionException, MojoFailureException {
    Process process;
    try {
      process =
          new ProcessBuilder(command)
              .directory(project.getBasedir())
              .redirectErrorStream(true)
              .start();
      process.getOutputStream().close();
    } catch (IOException e) {
      throw new MojoExecutionException(
          "Node could not be started as \"" + node
              + "\". Install it, or say where it is: <node>/path/to/node</node>",
          e);
    }
    try {
      String said =
          new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
      if (process.waitFor() != 0) {
        throw new MojoFailureException(
            said.isEmpty() ? "The Atscript generator failed" : said);
      }
      getLog().info(said);
    } catch (IOException e) {
      throw new MojoExecutionException("The Atscript generator could not be read", e);
    } catch (InterruptedException e) {
      process.destroy();
      Thread.currentThread().interrupt();
      throw new MojoExecutionException("Interrupted", e);
    }
  }

  private Path script() throws MojoFailureException {
    if (generator != null) {
      return generator.toPath();
    }
    for (File at = project.getBasedir(); at != null; at = at.getParentFile()) {
      Path file = at.toPath().resolve(GENERATOR);
      if (Files.isRegularFile(file)) {
        return file;
      }
    }
    throw new MojoFailureException(
        "The package @atscript/java is not installed in " + project.getBasedir()
            + ". Run: npm install --save-dev @atscript/java");
  }
}
