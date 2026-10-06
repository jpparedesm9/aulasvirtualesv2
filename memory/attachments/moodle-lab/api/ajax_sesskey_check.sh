B=http://localhost:8080; J=$(mktemp)
LT=$(curl -s -c $J -b $J $B/login/index.php | grep -o 'name="logintoken" value="[^"]*"' | head -1 | sed 's/.*value="//;s/"//')
curl -s -o /dev/null -c $J -b $J --data-urlencode "username=ws_student1" --data-urlencode "password=Pass1234!x" --data-urlencode "logintoken=$LT" $B/login/index.php
SK=$(curl -s -c $J -b $J $B/my/ | grep -o '"sesskey":"[^"]*"' | head -1 | sed 's/"sesskey":"//;s/"//')
W='[{"index":0,"methodname":"core_user_update_user_preferences","args":{"preferences":[{"name":"drawer-open-nav","value":"false"}]}}]'
echo "write fn bad sesskey:"; curl -s -c $J -b $J -H 'Content-Type: application/json' "$B/lib/ajax/service.php?sesskey=BAD" -d "$W" | cut -c1-400; echo
echo "write fn no sesskey:"; curl -s -c $J -b $J -H 'Content-Type: application/json' "$B/lib/ajax/service.php" -d "$W" | cut -c1-400; echo
echo "write fn good sesskey:"; curl -s -c $J -b $J -H 'Content-Type: application/json' "$B/lib/ajax/service.php?sesskey=$SK" -d "$W" | cut -c1-400; echo
