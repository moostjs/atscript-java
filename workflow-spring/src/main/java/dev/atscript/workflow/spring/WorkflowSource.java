package dev.atscript.workflow.spring;

import dev.atscript.workflow.Workflows;

/** A bean that has workflows without annotations, as a library makes them. */
public interface WorkflowSource {
  void addTo(Workflows.Builder workflows);
}
