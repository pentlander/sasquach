package com.pentlander.sasquach.ast;

import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.ast.expression.Expression;

public record Argument(Expression expression, Range range) implements Node {
  public Argument(Expression expression) {
    this(expression, expression.range());
  }

  @Override
  public String toPrettyString() {
    return expression.toPrettyString();
  }
}
