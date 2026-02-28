package com.pentlander.sasquach.type;

import static java.util.Objects.requireNonNull;

import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.ast.Node;
import java.lang.constant.ClassDesc;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Represents a type parameter that hasn't been resolved yet. It is essentially a placeholder that
 * gets replaced by the {@link TypeUnifier}.
 */
public final class TypeVariable implements Type, TypeNester {
  private final String name;
  private InnerType inner = new InnerType();

  private final Range range;

  /**
   * @param name captureName of the type variable.
   */
  TypeVariable(String name, Node context) {
    this.name = name;
    this.range = context.range();
  }

  TypeVariable(String name, Range range) {
    this.name = name;
    this.range = range;
  }

  public Range range() {
    return range;
  }

  public Optional<Type> resolvedType() {
    return Optional.ofNullable(inner.type);
  }

  void resolve(Type type) {
    inner.type = type;
  }

  void linkTo(TypeVariable other) {
    this.inner = other.inner;
  }

  @Override
  public String typeNameStr() {
    return name;
  }

  @Override
  public ClassDesc classDesc() {
    var type = inner.type;
    if (type == null) {
      throw new IllegalStateException("Unresolved type variable: " + name);
    }
    return type.classDesc();
  }

  @Override
  public String internalName() {
    return requireNonNull(inner.type).internalName();
  }

  @Override
  public boolean equals(Object obj) {
    return obj == this || obj instanceof TypeVariable other
        && name.equals(other.name)
        && inner.equals(other.inner);
  }

  @Override
  public int hashCode() {
    return Objects.hash(name, inner);
  }

  @Override
  public String toString() {
    return "TypeVariable[" + "name=" + name + ", inner=" + inner + ']';
  }

  @Override
  public String toPrettyString() {
    return inner.type != null ? inner.type.toPrettyString() : "unknown";
  }

  private static class InnerType {
    @Nullable private Type type = null;

    @Override
    public boolean equals(Object o) {
      return this == o || o instanceof InnerType other && Objects.equals(type, other.type);
    }

    @Override
    public int hashCode() {
      return Objects.hash(type);
    }

    @Override
    public String toString() {
      return "Inner" + Integer.toHexString(System.identityHashCode(this)) + "[" + "type=" + type
          + "]";
    }
  }
}
