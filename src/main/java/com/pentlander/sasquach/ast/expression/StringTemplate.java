package com.pentlander.sasquach.ast.expression;

import com.pentlander.sasquach.Range;
import java.util.List;

/**
 * String interpolation expression. Represents {@code "hello ${name}, age ${age} end"}.
 *
 * @param parts       n+1 literal string segments (can be empty strings for adjacent interpolations)
 * @param expressions n interpolated expressions
 * @param range       source range covering the entire template literal
 */
public record StringTemplate(
    List<String> parts,
    List<Expression> expressions,
    Range range
) implements Expression {
  public StringTemplate {
    if (parts.size() != expressions.size() + 1) {
      throw new IllegalArgumentException(
          "parts.size() must be expressions.size() + 1, got %d parts and %d expressions"
              .formatted(parts.size(), expressions.size()));
    }
  }
}
