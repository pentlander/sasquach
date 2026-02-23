package com.pentlander.sasquach.rdparser;

import com.pentlander.sasquach.RangedErrorList;
import org.jspecify.annotations.Nullable;

public record CompileResult<T extends @Nullable Object>(T item, RangedErrorList errors) {
  public static <T extends @Nullable Object> CompileResult<T> of(@Nullable T item, RangedErrorList errors) {
    return new CompileResult<>(item, errors);
  }

  public boolean hasError() {
    return !errors.isEmpty();
  }
}
