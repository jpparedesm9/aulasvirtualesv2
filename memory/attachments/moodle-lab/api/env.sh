D=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
J() { python3 -c "import json,sys;d=json.load(open('$D/tokens.local.json'));print(eval(sys.argv[1]))" "$1"; }
export TA=$(J "d['tokens']['admin']") TT=$(J "d['tokens']['teacher']") TS=$(J "d['tokens']['student1']") CID=$(J "d['courseid']")
export WS=$D/ws.sh
