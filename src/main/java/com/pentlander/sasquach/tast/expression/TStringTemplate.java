package com.pentlander.sasquach.tast.expression;

import com.pentlander.sasquach.Range;
import com.pentlander.sasquach.type.BuiltinType;
import com.pentlander.sasquach.type.Type;
import java.util.List;

/**
 * Typed string interpolation expression. All interpolated expressions must be {@code String}-typed.
 *
 * @param parts       n+1 literal string segments
 * @param expressions n typed interpolated expressions (all String-typed)
 * @param range       source range
 */
public record TStringTemplate(
    List<String> parts,
    List<TypedExpression> expressions,
    Range range
) implements TypedExpression {
  @Override
  public Type type() {
    return BuiltinType.STRING;
  }
}
