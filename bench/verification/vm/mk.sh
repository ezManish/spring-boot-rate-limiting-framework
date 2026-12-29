#!/bin/bash
set -euo pipefail
: "${VM_KERNEL:?}" "${QA_JAR:?}"
test ! -e base && test ! -e afs && test ! -e rfs || exit 1
mkdir -p base/{etc,dev,bin,usr/lib,sys,proc,tmp,root,run} rfs/usr/local/bin afs
cp "$(dirname "$0")/init" base/init
chmod +x base/init
ln -sfn usr/lib base/lib
ln -sfn usr/lib base/lib64
cp /usr/lib/initcpio/busybox base/bin/
for b in sh ip cat sleep; do ln -sf busybox base/bin/$b; done
cp -L /usr/bin/{mount,insmod} base/bin/
for f in $(modprobe -S "$(basename "$(dirname "$VM_KERNEL")")" --show-depends virtio_net |awk '{print $2}');do zstd -dc "$f" > base/$(basename "$f" .zst); done
tar xf redis.tar -C rfs usr/local/bin
cp -L /usr/lib/ld-linux-x86-64.so.2 base/usr/lib/
ldd base/bin/{mount,insmod,busybox} jre/bin/java jre/lib/{server/libjvm,libnet,libnio,libzip}.so rfs/usr/local/bin/{redis-server,redis-cli} |awk '$3~/^\//{print $3}' |sort -u |xargs cp -Lt base/usr/lib/
cp -L /usr/lib/{libstdc++.so.6,libgcc_s.so.1,libz.so.1,libm.so.6,libc.so.6} base/usr/lib/
cp -al jre afs/
cp "$QA_JAR" afs/test.jar
for d in rfs afs;do
 (for tree in base $d;do (cd $tree; find . -print0|cpio --null -o -H newc --owner=0:0);done) |zstd -T2 -1 > $d.cpio.zst
done
