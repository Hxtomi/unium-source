package com.llamalad7.mixinextras.injector.wrapoperation;

/** Compile-time stand-in, not packaged (see WrapOperation). */
public interface Operation<R> {
    R call(Object... args);
}
