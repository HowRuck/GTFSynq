/// The console's own values and ports: absent feed fields stay absent and are annotated `@Nullable`,
/// so a component reading a row knows which values may be missing without a protobuf presence flag.
@NullMarked
package org.example.gtfsynq.ui.data;

import org.jspecify.annotations.NullMarked;
