#!/bin/bash
# Uso: bk_diff.sh antes.tsv despues.tsv  -> tablas cuyo conteo cambió
join -t$'\t' -j1 <(sort $1) <(sort $2) | awk -F'\t' '$2!=$3{printf "%-45s %8d -> %8d  (%+d)\n",$1,$2,$3,$3-$2}'
