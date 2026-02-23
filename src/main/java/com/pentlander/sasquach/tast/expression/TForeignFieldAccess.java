package com.pentlander.sasquach.tast.expression;

import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.ast.id.Id;
import com.pentlander.sasquach.ast.id.TypeId;
import com.pentlander.sasquach.name.UnqualifiedName;
import com.pentlander.sasquach.type.ClassType;
import com.pentlander.sasquach.type.Type;

public sealed interface TForeignFieldAccess extends TypedExpression {

  Id id();
  ClassType ownerType();
  Type fieldType();

  default UnqualifiedName fieldName() {
    return id().name();
  }

  @Override
  default Type type() {
    return fieldType();
  }

  /** Static field access: TypeName#field */
  record Static(TypeId classAlias, Id id, ClassType ownerType,
                Type fieldType) implements TForeignFieldAccess {
    @Override
    public Range range() {
      return classAlias.range().join(id.range());
    }

    @Override
    public String toPrettyString() {
      return classAlias.name() + "#" + id.name();
    }
  }

  /** Instance field access: expr#field */
  record Instance(TypedExpression expr, Id id, ClassType ownerType,
                  Type fieldType) implements TForeignFieldAccess {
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
