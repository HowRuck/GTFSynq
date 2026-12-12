/// The view models hold no nulls on purpose: a signal carries the state of one rendered thing, and
/// every state is a value. Annotating the package says so, so reading a signal's value is a use of
/// a present value rather than of an unknown one — Vaadin's `Signal<T extends @Nullable Object>`
/// leaves the nullness of `get()` to its caller.
@NullMarked
package org.example.gtfsynq.ui.viewmodel;

import org.jspecify.annotations.NullMarked;
