package com.pentlander.sasquach;

import java.util.List;

public class CompilationException extends Exception {
  private static final int MAX_DISPLAYED_ERRORS = 10;
  private final List<? extends Error> errors;

  public CompilationException(Source source, List<? extends Error> errors) {
    super(errorMessage(Sources.single(source), errors));
    this.errors = errors;
  }

  public CompilationException(Sources sources, List<? extends Error> errors) {
    super(errorMessage(sources, errors));
    this.errors = errors;
  }

  private static String errorMessage(Sources sources, List<? extends Error> errors) {
    StringBuilder stringBuilder = new StringBuilder();
    int displayed = Math.min(errors.size(), MAX_DISPLAYED_ERRORS);
    for (int i = 0; i < displayed; i++) {
      Error compileError = errors.get(i);
      var label = compileError.phase().label();
      var phaseStr = label.isEmpty() ? "" : "[%s] ".formatted(label);
      stringBuilder.append("%serror: %s\n".formatted(phaseStr, compileError.toPrettyString(sources)));
    }
    int remaining = errors.size() - displayed;
    if (remaining > 0) {
      stringBuilder.append("... and %d more error%s\n".formatted(
          remaining, remaining == 1 ? "" : "s"));
    }
    return stringBuilder.toString();
  }

  public List<? extends Error> errors() {
    return errors;
  }
}
