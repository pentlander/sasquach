package com.pentlander.sasquach.runtime.bootstrap;

import java.lang.constant.ClassDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;

public sealed interface Func {
  ClassDesc CD = Func.class.describeConstable().orElseThrow();

  record NamedFunc(Object inner) implements Func {
  }

  record AnonFunc(MethodHandle inner) implements Func {}

  static Func named(Object inner) {
    return new NamedFunc(inner);
  }

  /**
   * Convert an Object to a Func. If the value is already a Func, return it as-is.
   * Otherwise wrap in NamedFunc. Used by the type converter to avoid double-wrapping.
   */
  static Func toFunc(Object value) {
    return value instanceof Func f ? f : new NamedFunc(value);
  }

  static Func anon(MethodHandle methodHandle, Object[] captures) {
    return new AnonFunc(MethodHandles.insertArguments(methodHandle, 0, captures));
  }

  static boolean namedFuncEquals(Object funcA, Object targetA, Object funcB, Object targetB) {
    return (funcA.equals(funcB) || funcA instanceof NamedFunc(var inner) && inner.equals(funcB)
        || funcB instanceof NamedFunc(var inner) && inner.equals(funcA)) && targetA.equals(targetB);
  }
}
