#!/bin/sh
# Builds the NPU program for Qualcomm's simulator and the step tests. Runs in the build container after
# "tools/build-native.sh dryrun".   tools/npusim/build.sh [81|79|75|73]
set -e
ROOT=$(cd "$(dirname "$0")/../.." && pwd); V=${1:-81}
SDK=$(dirname "$(ls /opt/hexagon/*/hexagon_sdk.json | head -1)")
T=$(ls -d "$SDK"/tools/HEXAGON_Tools/*/Tools | head -1)
GGML=$ROOT/native/sdcpp/ggml; HTP=$GGML/src/ggml-hexagon/htp
B=$ROOT/build/npusim/v$V; mkdir -p "$B/obj"; cd "$B"
Q=$SDK/rtos/qurt/computev$V; L=$T/target/hexagon/lib/v$V/G0
case $V in 81) CORE=v81qa_1 ;; *) CORE=v${V}na_1 ;; esac
CC="$T/bin/hexagon-clang -mv$V -G0 -O2 -mhvx -mhvx-length=128B -mhmx -fdata-sections -DNDEBUG=1 -w"
INC="-I$B -I$SDK/incs -I$SDK/incs/stddef -I$SDK/ipc/fastrpc/incs -I$SDK/ipc/fastrpc/rtld/ship/inc -I$Q/include -I$Q/include/qurt -I$Q/include/posix \
 -I$GGML/include -I$GGML/src -I$GGML/src/ggml-hexagon -I$HTP -I$SDK/utils/sim_utils/src -I$SDK/libs/atomic/inc"
"$SDK/ipc/fastrpc/qaic/bin/qaic" -mdll -o "$B" -I"$SDK/incs" -I"$SDK/incs/stddef" "$HTP/htp_iface.idl"
OBJ=
for s in "$ROOT"/tools/npusim/*.c "$HTP"/*.c "$SDK"/utils/sim_utils/src/*.c; do
  case $s in */hmx-w8a8-gemm.c|*/hmx-w4a8-gemm.c) continue ;; esac  # plain-w8.c and plain-w4.c have them
  o=obj/$(basename "$s" .c).o; OBJ="$OBJ $o"
  case $s in */audio-ops.c) PLAIN=$ROOT/tools/npusim/plain-f16.h; [ "$PLAIN" -nt "$o" ] && rm -f "$o"; PLAIN="-include $PLAIN" ;; *) PLAIN= ;; esac
  [ "$o" -nt "$s" ] && [ -z "$ALL" ] && continue
  case $s in */conv2d-ops.c)
    { echo 'static void plain_conv2d_worker(void * data);'; sed 's/make_desc(conv2d_hmx_worker/make_desc(plain_conv2d_worker/' "$s"; cat "$ROOT/tools/npusim/plain-conv.h"; } > conv2d-ops.c
    s=$B/conv2d-ops.c ;; esac
  # For v81 the compiler turns numbers into another form twice in this file, unless it works on the whole program at the end, as it does for the
  # phone. tools/check-formats.py looks for that in the phone's programs.
  case $s in */cpy-ops.c) PLAIN=-flto ;; esac
  $CC $INC $PLAIN -c "$s" -o "$o" & n=$((${n:-0} + 1)); [ $((n % 16)) = 0 ] && wait
done; wait
"$T/bin/hexagon-clang" -mv$V -G0 -nodefaultlibs -nostdlib -Wl,-L"$L" -Wl,-L"$T/target/hexagon/lib" -Wl,--section-start -Wl,.interp=0x23000000 \
  -Wl,--dynamic-linker= -Wl,--force-dynamic -Wl,-E -Wl,-z -Wl,muldefs -o runner -Wl,--start-group "$L/init.o" "$Q/lib/crt1.o" "$Q/lib/debugmon.o" $OBJ \
  "$Q/lib/libqurt.a" "$L/libc.a" "$L/libqcc.a" "$L/libhexagon.a" "$Q/lib/libqurtcfs.a" "$Q/lib/libtimer_island.a" "$Q/lib/libtimer_main.a" "$Q/lib/libposix.a" \
  "$L/fini.o" -Wl,--end-group
printf '%s --csr_base=0xFC900000 --irq_p=3 --freq=19200000 --cnttid=1\n%s 32 0xFC910000\n' "$T/lib/iss/qtimer.so" "$T/lib/iss/l2vic.so" > q6ss.cfg
echo "$Q/debugger/lnx64/qurt_model.so" > osam.cfg
cat > sim <<S
#!/bin/sh
# sim <folder with batch.in>
cd "\$1" && exec $T/bin/hexagon-sim -m$CORE --simulated_returnval --quiet \$NPUSIM_OPTIONS --usefs "\$1" --pmu_statsfile "\$1/pmu.txt" --cosim_file $B/q6ss.cfg \\
  --l2tcm_base 0xd800 --subsystem_base 0xFC90 --rtos $B/osam.cfg $Q/sdksim_bin/runelf.pbn -- $B/runner
S
chmod +x sim
D=$ROOT/build/dryrun/ggml/src
clang++ -std=c++17 -O2 -fopenmp -I"$GGML/include" -o "$ROOT/build/npusim/steps" "$ROOT/tools/npusim/steps.cpp" -Wl,--start-group "$D/libggml.a" "$D/libggml-base.a" \
  "$D/libggml-cpu.a" "$D/ggml-hexagon/libggml-hexagon.a" -Wl,--end-group -fopenmp -ldl -lpthread
ls -l runner "$ROOT/build/npusim/steps"
