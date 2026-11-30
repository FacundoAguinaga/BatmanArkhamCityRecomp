/* UE3's render command ring (FRingBuffer, GRenderCommandBuffer at 0x1656B20) between the game thread and the
 * rendering thread. It is lock-free and relies on x86's store order: the game thread constructs a command, then
 * Commit publishes the new write pointer; the rendering thread reads the write pointer, then the command. On ARM
 * the two can be seen in the other order, and the rendering thread called a command whose vtable was not yet
 * written (a read of guest address 4 in sub_005BCCA0). It showed once Direct3D stopped taking the host lock,
 * whose acquire/release had ordered the two threads as a side effect. The wraps add the fences x86 implies:
 *   sub_00416230  AllocationContext constructor: reads the read pointer       -> acquire after
 *   sub_00416AC0  AllocationContext::Commit: stores the write pointer          -> release before
 *   sub_004162A0  BeginRead: reads the write pointer, returns the command      -> acquire after
 *   sub_004162F0  FinishRead: stores the read pointer after the command ran    -> release before
 */
#include "host.h"

extern void __real_sub_00416230(void), __real_sub_00416AC0(void), __real_sub_004162A0(void), __real_sub_004162F0(void);

void __wrap_sub_00416230(void) { __real_sub_00416230(); __atomic_thread_fence(__ATOMIC_ACQUIRE); }
void __wrap_sub_00416AC0(void) { __atomic_thread_fence(__ATOMIC_RELEASE); __real_sub_00416AC0(); }
void __wrap_sub_004162A0(void) { __real_sub_004162A0(); __atomic_thread_fence(__ATOMIC_ACQUIRE); }
void __wrap_sub_004162F0(void) { __atomic_thread_fence(__ATOMIC_RELEASE); __real_sub_004162F0(); }
