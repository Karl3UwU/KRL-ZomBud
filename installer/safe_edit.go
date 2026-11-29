package main

// Safe edits of files the installer does not own: the game's ProjectZomboid64.json and Steam's localconfig.vdf.
// Both are edited in place so that keys and formatting we don't own survive, a one-time backup is kept, and the
// new content is written atomically (temp file in the same folder, then rename over the original).

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

// BACKUP_SUFFIX names the backup kept next to an edited file. It is written once, before the first edit, and never
// overwritten, so it holds the file as it was before KRL ZomBud first touched it.
const BACKUP_SUFFIX = ".krl-bak"

// renameFile is os.Rename; tests replace it to simulate a failed write.
var renameFile = os.Rename

// writeFileAtomic writes data to a temp file in path's folder and renames it over path. On any error the original
// file is left as it was and the temp file is removed.
func writeFileAtomic(path string, data []byte, perm os.FileMode) (err error) {
	if info, statErr := os.Stat(path); statErr == nil {
		perm = info.Mode().Perm()
	}
	tmp, err := os.CreateTemp(filepath.Dir(path), filepath.Base(path)+".krl-tmp-*")
	if err != nil {
		return err
	}
	tmpPath := tmp.Name()
	defer func() {
		if err != nil {
			_ = os.Remove(tmpPath)
		}
	}()
	if _, err = tmp.Write(data); err != nil {
		tmp.Close()
		return err
	}
	if err = tmp.Sync(); err != nil {
		tmp.Close()
		return err
	}
	if err = tmp.Close(); err != nil {
		return err
	}
	if err = os.Chmod(tmpPath, perm); err != nil {
		return err
	}
	return renameFile(tmpPath, path)
}

// backupOnce saves original as path+BACKUP_SUFFIX unless that backup already exists.
func backupOnce(path string, original []byte) error {
	backupPath := path + BACKUP_SUFFIX
	if _, err := os.Lstat(backupPath); err == nil {
		return nil
	} else if !os.IsNotExist(err) {
		return err
	}
	if err := writeFileAtomic(backupPath, original, 0644); err != nil {
		return fmt.Errorf("could not back up %s: %v", path, err)
	}
	return nil
}

// replaceFileSafely backs up the current content of path (once) and writes the new content atomically.
func replaceFileSafely(path string, original []byte, updated []byte) error {
	if err := backupOnce(path, original); err != nil {
		return err
	}
	return writeFileAtomic(path, updated, 0644)
}

// ---------------------------------------------------------------------------------------------------------------
// ProjectZomboid64.json

var utf8BOM = []byte{0xEF, 0xBB, 0xBF}

type jsonMember struct {
	key   string
	value json.RawMessage
}

// updateJSONLauncher rewrites only the top-level "vmArgs" array of the launcher JSON. Every other key, nested or
// not, keeps its value and position; the file is re-indented with tabs like the game's own file. A missing file is
// not an error (nothing to patch).
func updateJSONLauncher(path string, mutate func([]string) ([]string, bool)) (bool, error) {
	input, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			return false, nil
		}
		return false, err
	}
	output, changed, err := updateJSONLauncherBytes(input, mutate)
	if err != nil {
		return false, fmt.Errorf("%s: %v", path, err)
	}
	if !changed {
		return false, nil
	}
	return true, replaceFileSafely(path, input, output)
}

func updateJSONLauncherBytes(input []byte, mutate func([]string) ([]string, bool)) ([]byte, bool, error) {
	body := input
	hasBOM := bytes.HasPrefix(body, utf8BOM)
	if hasBOM {
		body = body[len(utf8BOM):]
	}
	members, err := decodeJSONObjectMembers(body)
	if err != nil {
		return nil, false, err
	}

	changed := false
	foundVMArgs := false
	for i := range members {
		if members[i].key != "vmArgs" {
			continue
		}
		foundVMArgs = true
		var args []string
		if err := json.Unmarshal(members[i].value, &args); err != nil {
			return nil, false, fmt.Errorf("vmArgs: %v", err)
		}
		newArgs, argsChanged := mutate(args)
		if !argsChanged {
			continue
		}
		raw, err := marshalJSONNoEscape(newArgs)
		if err != nil {
			return nil, false, err
		}
		members[i].value = raw
		changed = true
	}
	if !foundVMArgs {
		newArgs, argsChanged := mutate(nil)
		if argsChanged {
			raw, err := marshalJSONNoEscape(newArgs)
			if err != nil {
				return nil, false, err
			}
			members = append(members, jsonMember{key: "vmArgs", value: raw})
			changed = true
		}
	}
	if !changed {
		return input, false, nil
	}

	output, err := encodeJSONObjectMembers(members)
	if err != nil {
		return nil, false, err
	}
	if bytes.Contains(input, []byte("\r\n")) {
		output = bytes.ReplaceAll(output, []byte("\n"), []byte("\r\n"))
	}
	if hasBOM {
		output = append(append([]byte{}, utf8BOM...), output...)
	}
	return output, true, nil
}

// decodeJSONObjectMembers splits a JSON object into its top-level members, in file order, keeping each value raw.
func decodeJSONObjectMembers(data []byte) ([]jsonMember, error) {
	dec := json.NewDecoder(bytes.NewReader(data))
	tok, err := dec.Token()
	if err != nil {
		return nil, err
	}
	if delim, ok := tok.(json.Delim); !ok || delim != '{' {
		return nil, errors.New("launcher JSON is not an object")
	}
	var members []jsonMember
	for dec.More() {
		tok, err := dec.Token()
		if err != nil {
			return nil, err
		}
		key, ok := tok.(string)
		if !ok {
			return nil, fmt.Errorf("unexpected token %v", tok)
		}
		var value json.RawMessage
		if err := dec.Decode(&value); err != nil {
			return nil, err
		}
		members = append(members, jsonMember{key: key, value: value})
	}
	if _, err := dec.Token(); err != nil { // closing brace
		return nil, err
	}
	if _, err := dec.Token(); err == nil {
		return nil, errors.New("unexpected data after the launcher JSON object")
	}
	return members, nil
}

func encodeJSONObjectMembers(members []jsonMember) ([]byte, error) {
	var buf bytes.Buffer
	buf.WriteString("{")
	for i, m := range members {
		if i > 0 {
			buf.WriteString(",")
		}
		buf.WriteString("\n\t")
		key, err := marshalJSONNoEscape(m.key)
		if err != nil {
			return nil, err
		}
		buf.Write(key)
		buf.WriteString(": ")
		var compact bytes.Buffer
		if err := json.Compact(&compact, m.value); err != nil {
			return nil, err
		}
		if err := json.Indent(&buf, compact.Bytes(), "\t", "\t"); err != nil {
			return nil, err
		}
	}
	if len(members) > 0 {
		buf.WriteString("\n")
	}
	buf.WriteString("}\n")
	return buf.Bytes(), nil
}

func marshalJSONNoEscape(v interface{}) ([]byte, error) {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(v); err != nil {
		return nil, err
	}
	return bytes.TrimRight(buf.Bytes(), "\n"), nil
}

// ---------------------------------------------------------------------------------------------------------------
// localconfig.vdf

// vdfAppsPath is where Steam keeps per-app settings in localconfig.vdf; the same path findPZLaunchConfig reads.
var vdfAppsPath = []string{"UserLocalConfigStore", "Software", "Valve", "Steam", "Apps"}

type vdfTokenKind int

const (
	vdfString vdfTokenKind = iota
	vdfOpen
	vdfClose
)

type vdfToken struct {
	kind       vdfTokenKind
	value      string // unescaped text for vdfString
	start, end int    // byte span in the file, quotes included
}

// tokenizeVDF splits VDF text into strings and braces, skipping whitespace and // comments. Braces inside quoted
// strings are part of the string. A backslash escapes the next character, as in the parser used for reading.
func tokenizeVDF(data string) ([]vdfToken, error) {
	var tokens []vdfToken
	i := 0
	for i < len(data) {
		c := data[i]
		switch {
		case c == ' ' || c == '\t' || c == '\r' || c == '\n':
			i++
		case c == '/' && i+1 < len(data) && data[i+1] == '/':
			for i < len(data) && data[i] != '\n' {
				i++
			}
		case c == '{':
			tokens = append(tokens, vdfToken{kind: vdfOpen, start: i, end: i + 1})
			i++
		case c == '}':
			tokens = append(tokens, vdfToken{kind: vdfClose, start: i, end: i + 1})
			i++
		case c == '"':
			start := i
			var sb strings.Builder
			i++
			closed := false
			for i < len(data) {
				ch := data[i]
				if ch == '\\' && i+1 < len(data) {
					sb.WriteByte(data[i+1])
					i += 2
					continue
				}
				if ch == '"' {
					i++
					closed = true
					break
				}
				sb.WriteByte(ch)
				i++
			}
			if !closed {
				return nil, fmt.Errorf("unterminated string at byte %d", start)
			}
			tokens = append(tokens, vdfToken{kind: vdfString, value: sb.String(), start: start, end: i})
		default:
			start := i
			for i < len(data) && !strings.ContainsRune(" \t\r\n{}\"", rune(data[i])) {
				i++
			}
			tokens = append(tokens, vdfToken{kind: vdfString, value: data[start:i], start: start, end: i})
		}
	}
	return tokens, nil
}

// vdfBlock is a "key" { ... } block: indices of its key token and its braces in the token list.
type vdfBlock struct {
	key, open, close int
}

// vdfChildren lists the direct children of the block whose braces are at tokens[open] and tokens[close]
// (open = -1, close = len(tokens) for the top level). Blocks go in blocks; key/value pairs as indices of the key.
func vdfChildren(tokens []vdfToken, open, close int) (blocks []vdfBlock, pairs []int, err error) {
	i := open + 1
	for i < close {
		if tokens[i].kind != vdfString {
			return nil, nil, fmt.Errorf("unexpected brace at byte %d", tokens[i].start)
		}
		if i+1 >= close {
			return nil, nil, fmt.Errorf("key %q at byte %d has no value", tokens[i].value, tokens[i].start)
		}
		switch tokens[i+1].kind {
		case vdfString:
			pairs = append(pairs, i)
			i += 2
		case vdfOpen:
			end, err := vdfMatchingClose(tokens, i+1)
			if err != nil {
				return nil, nil, err
			}
			blocks = append(blocks, vdfBlock{key: i, open: i + 1, close: end})
			i = end + 1
		default:
			return nil, nil, fmt.Errorf("unexpected '}' at byte %d", tokens[i+1].start)
		}
	}
	return blocks, pairs, nil
}

func vdfMatchingClose(tokens []vdfToken, open int) (int, error) {
	depth := 0
	for j := open; j < len(tokens); j++ {
		switch tokens[j].kind {
		case vdfOpen:
			depth++
		case vdfClose:
			depth--
			if depth == 0 {
				return j, nil
			}
		}
	}
	return 0, fmt.Errorf("unclosed block at byte %d", tokens[open].start)
}

func vdfFindBlock(tokens []vdfToken, parent vdfBlock, key string) (vdfBlock, bool, error) {
	blocks, _, err := vdfChildren(tokens, parent.open, parent.close)
	if err != nil {
		return vdfBlock{}, false, err
	}
	for _, b := range blocks {
		if strings.EqualFold(tokens[b.key].value, key) {
			return b, true, nil
		}
	}
	return vdfBlock{}, false, nil
}

// lineIndent returns the spaces and tabs that start the line holding byte offset pos.
func lineIndent(data string, pos int) string {
	lineStart := strings.LastIndexByte(data[:pos], '\n') + 1
	end := lineStart
	for end < len(data) && (data[end] == ' ' || data[end] == '\t') {
		end++
	}
	return data[lineStart:end]
}

// editVDFLaunchOptions reads localconfig.vdf, passes the current Project Zomboid launch options to mutate and, if
// it reports a change, writes the new value into the 108600 block under UserLocalConfigStore > Software > Valve >
// Steam > Apps only. The rest of the file is kept byte for byte. A backup is written once and the file is replaced
// atomically. It reports whether the file changed.
func editVDFLaunchOptions(path string, mutate func(string) (string, bool)) (bool, error) {
	input, err := os.ReadFile(path)
	if err != nil {
		return false, err
	}
	output, changed, err := editVDFLaunchOptionsBytes(string(input), mutate)
	if err != nil {
		return false, fmt.Errorf("%s: %v", path, err)
	}
	if !changed {
		return false, nil
	}
	return true, replaceFileSafely(path, input, []byte(output))
}

func editVDFLaunchOptionsBytes(data string, mutate func(string) (string, bool)) (string, bool, error) {
	tokens, err := tokenizeVDF(data)
	if err != nil {
		return "", false, err
	}
	block := vdfBlock{key: -1, open: -1, close: len(tokens)}
	for _, key := range vdfAppsPath {
		next, found, err := vdfFindBlock(tokens, block, key)
		if err != nil {
			return "", false, err
		}
		if !found {
			return "", false, fmt.Errorf("key %s not found", key)
		}
		block = next
	}
	apps := block

	newline := "\n"
	if strings.Contains(data, "\r\n") {
		newline = "\r\n"
	}

	pz, found, err := vdfFindBlock(tokens, apps, PZ_APP_ID)
	if err != nil {
		return "", false, err
	}
	if !found {
		newOpts, changed := mutate("")
		if !changed {
			return data, false, nil
		}
		// Insert a new app block before the closing brace of Apps, one level deeper than that brace.
		closeTok := tokens[apps.close]
		indent := lineIndent(data, closeTok.start)
		inner := indent + "\t"
		insert := inner + `"` + PZ_APP_ID + `"` + newline + inner + "{" + newline +
			inner + "\t" + `"LaunchOptions"` + "\t\t" + `"` + escapeVDFString(newOpts) + `"` + newline +
			inner + "}" + newline
		return insertBeforeLine(data, closeTok.start, insert), true, nil
	}

	_, pairs, err := vdfChildren(tokens, pz.open, pz.close)
	if err != nil {
		return "", false, err
	}
	for _, k := range pairs {
		if !strings.EqualFold(tokens[k].value, "LaunchOptions") {
			continue
		}
		valueTok := tokens[k+1]
		newOpts, changed := mutate(valueTok.value)
		if !changed {
			return data, false, nil
		}
		return data[:valueTok.start] + `"` + escapeVDFString(newOpts) + `"` + data[valueTok.end:], true, nil
	}

	newOpts, changed := mutate("")
	if !changed {
		return data, false, nil
	}
	closeTok := tokens[pz.close]
	indent := lineIndent(data, closeTok.start) + "\t"
	insert := indent + `"LaunchOptions"` + "\t\t" + `"` + escapeVDFString(newOpts) + `"` + newline
	return insertBeforeLine(data, closeTok.start, insert), true, nil
}

// insertBeforeLine inserts text (which ends in a newline) at the start of the line holding pos when only
// whitespace precedes pos on that line; otherwise it puts it on a new line right before pos.
func insertBeforeLine(data string, pos int, text string) string {
	lineStart := strings.LastIndexByte(data[:pos], '\n') + 1
	if strings.TrimLeft(data[lineStart:pos], " \t") == "" {
		return data[:lineStart] + text + data[lineStart:]
	}
	newline := "\n"
	if strings.HasSuffix(text, "\r\n") {
		newline = "\r\n"
	}
	return data[:pos] + newline + text + data[pos:]
}
