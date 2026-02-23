package com.pentlander.sasquach.ast.expression;

import com.pentlander.sasquach.Range;

public record Negate(Expression expression, Range range) implements Expression {}
