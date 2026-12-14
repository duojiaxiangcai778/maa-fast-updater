#!/system/bin/sh
# 用法: sh speedtest.sh <url> <总字节数> <并发数>
URL="$1"
TOTAL="$2"
N="$3"
CHUNK=$((TOTAL / N))
START=$(date +%s%N)
i=0
while [ $i -lt $N ]; do
  A=$((i * CHUNK))
  B=$((A + CHUNK - 1))
  curl -s -o /dev/null -r "$A-$B" -m 30 "$URL" &
  i=$((i + 1))
done
wait
END=$(date +%s%N)
MS=$(( (END - START) / 1000000 ))
if [ "$MS" -le 0 ]; then MS=1; fi
BYTES=$((CHUNK * N))
BPS=$(( BYTES * 1000 / MS ))
echo "并发=$N 字节=$BYTES 耗时=${MS}ms 合计=$((BPS / 1024))KB/s"
