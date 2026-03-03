package com.pentlander.sasquach;

/**
 * A compile time error.
 */
public sealed interface Error permits RangedError {
  /** Compiler phase that produced this error. */
  enum Phase {
    /** No specific phase (e.g. generic errors). */
    NONE(""),
    /** Parsing phase (scanner + parser). */
    PARSE("parse"),
    /** AST validation phase. */
    VALIDATE("validate"),
    /** Name resolution phase. */
    NAME("name"),
    /** Type checking phase. */
    TYPE("type");

    private final String label;

    Phase(String label) {
      this.label = label;
    }

    /** Display label for error output, empty string for {@link #NONE}. */
    public String label() {
      return label;
    }
  }

  /**
   * Returns a prettified string of the error. It should contain a highlight of the affected source
   * code.
   *
   * @param source the source code for the file affected.
   * @return prettified error string.
   */
  String toPrettyString(Sources source);

  /** Compiler phase that produced this error. */
  default Phase phase() { return Phase.NONE; }
}
