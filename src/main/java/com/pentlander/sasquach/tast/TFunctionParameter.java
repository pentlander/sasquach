package com.pentlander.sasquach.tast;

import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.ast.id.Id;
import com.pentlander.sasquach.name.UnqualifiedName;
import com.pentlander.sasquach.tast.expression.TLocalVariable;
import com.pentlander.sasquach.type.Type;

/**
 * Function parameter with a resolved type.
 */
public record TFunctionParameter(Id id, Type type, Range range) implements TLocalVariable {
  public UnqualifiedName name() {
    return id.name();
  }

  @Override
  public String toPrettyString() {
    return name() + ": " + type().toPrettyString();
  }
}
