#!/bin/sh
case "$1" in
  get) echo "username=songsir-hub"; echo "password=$(cat "$HOME/.workbuddy/gh_cred.txt")" ;;
  store) cat > "$HOME/.workbuddy/gh_cred.txt" ;;
esac
