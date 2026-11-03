#pragma once

namespace arirang {

// Atomically replaces the first patchable instruction of `target` with a
// B instruction that branches to a relay page allocated within the +/-128 MB
// reach of an unaligned B, which then jumps to `handler` with a full 64-bit
// address.
//
// A leading BTI and/or PACIASP/PACIBSP landing sequence is preserved: the
// relay authenticates the preserved PAC before entering the independently
// PAC-protected handler, so PAC-signed callers still verify.
//
// When `out_trampoline` is non-null it receives a callable replay of the
// instruction that was displaced, so the handler can invoke the original. The
// displaced instruction must not be PC-relative (B/BL, ADR/ADRP, literals,
// conditional branches): relocating those is unsupported, and the install is
// refused rather than performed incorrectly.
//
// Lifetime: the hook is permanent for the life of the process. There is no
// uninstall — the RX relay page is intentionally never unmapped and the
// original instruction is never restored.
//
// The relay jumps via x16, a procedure-call scratch register. A well-formed
// function entry cannot rely on an incoming x16 value.
bool inline_hook_branch(void *target, void *handler, void **out_trampoline);

} // namespace arirang
