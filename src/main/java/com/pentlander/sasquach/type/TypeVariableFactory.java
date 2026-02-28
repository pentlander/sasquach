package com.pentlander.sasquach.type;

import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.ast.Node;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Centralized factory for creating {@link TypeVariable} instances. Tracks all created
 * type variables so that unresolved ones can be detected after type checking.
 */
public final class TypeVariableFactory {
  private final List<TypeVariable> typeVars = new ArrayList<>();

  /** Create a type variable with a source location from an AST node. */
  public TypeVariable create(String name, Node context) {
    var typeVar = new TypeVariable(name, context);
    typeVars.add(typeVar);
    return typeVar;
  }

  /** Create a type variable with an explicit range (for compiler-generated variables). */
  public TypeVariable create(String name, Range range) {
    var typeVar = new TypeVariable(name, range);
    typeVars.add(typeVar);
    return typeVar;
  }

  /**
   * Create an ephemeral type variable that is NOT tracked for unresolved checks.
   * Used for freshening rank-2 type parameters during unification — these are
   * internal to a single unification pass and don't represent user-visible type variables.
   */
  public TypeVariable createEphemeral(String name) {
    return new TypeVariable(name, Range.NONE);
  }

  /** Track an externally-created type variable (e.g., after confirming an overload match). */
  public void track(TypeVariable typeVar) {
    typeVars.add(typeVar);
  }

  /** Track multiple externally-created type variables. */
  public void trackAll(java.util.Collection<TypeVariable> vars) {
    typeVars.addAll(vars);
  }

  /** All type variables created or tracked by this factory. */
  public List<TypeVariable> typeVars() {
    return Collections.unmodifiableList(typeVars);
  }
}
