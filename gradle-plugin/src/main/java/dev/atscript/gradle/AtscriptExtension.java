package dev.atscript.gradle;

import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;

/**
 * How Java classes are generated from the models of a project:
 *
 * <pre>{@code
 * atscript {
 *   packageName = "com.acme.models"
 * }
 * }</pre>
 */
public interface AtscriptExtension {
  /** The Java package of the classes. */
  Property<String> getPackageName();

  /** The {@code atscript.config} file. By default the one Atscript tools find from the project. */
  RegularFileProperty getConfig();

  /**
   * The files a change of which makes the classes anew. By default every {@code .as} file of the
   * project. Add those the config takes from elsewhere: {@code models.from("../models")}.
   */
  ConfigurableFileCollection getModels();

  /** The program that runs Node, by default {@code node}. */
  Property<String> getNode();

  /**
   * The script of the generator. By default that of {@code @atscript/java}, in the {@code
   * node_modules} of the project or of a directory around it.
   */
  RegularFileProperty getGenerator();
}
