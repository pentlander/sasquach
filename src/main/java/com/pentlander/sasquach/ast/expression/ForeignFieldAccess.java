package com.pentlander.sasquach.ast.expression;

import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.ast.id.Id;
import com.pentlander.sasquach.ast.id.TypeId;

/**
 * Access a field on a foreign (Java) class.
 */
public sealed interface ForeignFieldAccess extends Expression {

  Id id();

  default String fieldName() {
    return id().name().toString();
  }

  /** Static field access: {@code System#out} */
  record Static(TypeId classAlias, Id id) implements ForeignFieldAccess {
    @Override
    public Range range() {
      return classAlias.range().join(id.range());
    }

    @Override
    public String toPrettyString() {
      return classAlias.name() + "#" + id.name();
    }
  }

  /** Instance field access: {@code box#i} */
  record Instance(Expression expr, Id id) implements ForeignFieldAccess {
    @Override
    public Range range() {
      return expr.range().join(id.range());
    }

    @Override
    public String toPrettyString() {
      return expr.toPrettyString() + "#" + id.name();
    }
  }
}
