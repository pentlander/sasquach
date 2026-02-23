package com.pentlander.sasquach.tast.expression;

import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.type.Type;

public record TNegate(TypedExpression expr, Range range) implements TypedExpression {
  @Override
  public Type type() {
    return expr.type();
  }
}
