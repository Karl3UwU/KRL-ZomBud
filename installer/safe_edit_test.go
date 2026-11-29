package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const launcherJSONWithExtras = "{\n" +
	"\t\"mainClass\": \"zombie/gameStates/MainScreenState\",\n" +
	"\t\"futureTopLevel\": {\"nested\": {\"deep\": [1, 2, {\"x\": \"<&>\"}]}, \"flag\": true},\n" +
	"\t\"classpath\": [\n\t\t\".\"\n\t],\n" +
	"\t\"vmArgs\": [\n\t\t\"-Xmx3072m\"\n\t],\n" +
	"\t\"windows\": {\n\t\t\"6.1\": {\n\t\t\t\"vmArgs\": [\n\t\t\t\t\"-XX:+UseG1GC\"\n\t\t\t],\n\t\t\t\"extraNested\": 7\n\t\t}\n\t},\n" +
	"\t\"zzLast\": null\n" +
	"}\n"

func TestJSONLauncherPreservesUnknownKeys(t *testing.T) {
	pzPath := t.TempDir()
	path := filepath.Join(pzPath, "ProjectZomboid64.json")
	writeTestFile(t, path, launcherJSONWithExtras)

	changed, err := patchJSONLauncher(pzPath)
	if err != nil || !changed {
		t.Fatalf("patchJSONLauncher() = %v, %v", changed, err)
	}
	patched := readTestFile(t, path)
	for _, want := range []string{`"futureTopLevel": {`, `"deep": [`, `"x": "<&>"`, `"extraNested": 7`, `"zzLast": null`, `"-agentlib:zbNative"`} {
		if !strings.Contains(patched, want) {
			t.Errorf("patched file lost %s:\n%s", want, patched)
		}
	}
	// Key order is kept.
	order := []string{`"mainClass"`, `"futureTopLevel"`, `"classpath"`, `"vmArgs"`, `"windows"`, `"zzLast"`}
	last := -1
	for _, key := range order {
		i := strings.Index(patched, key)
		if i <= last {
			t.Fatalf("key %s out of order:\n%s", key, patched)
		}
		last = i
	}
	// Only the top-level vmArgs gets the hook.
	if strings.Count(patched, "-agentlib:zbNative") != 1 {
		t.Fatalf("hook added more than once:\n%s", patched)
	}

	// The backup holds the original bytes.
	if got := readTestFile(t, path+BACKUP_SUFFIX); got != launcherJSONWithExtras {
		t.Fatalf("backup = %q, want original", got)
	}

	changed, err = unpatchJSONLauncher(pzPath)
	if err != nil || !changed {
		t.Fatalf("unpatchJSONLauncher() = %v, %v", changed, err)
	}
	unpatched := readTestFile(t, path)
	if strings.Contains(unpatched, "zbNative") {
		t.Fatalf("hook still present:\n%s", unpatched)
	}
	// After a round trip, the file is the original re-indented: same JSON members, same order.
	wantMembers, _ := decodeJSONObjectMembers([]byte(launcherJSONWithExtras))
	gotMembers, err := decodeJSONObjectMembers([]byte(unpatched))
	if err != nil || len(gotMembers) != len(wantMembers) {
		t.Fatalf("round trip members = %d (%v), want %d", len(gotMembers), err, len(wantMembers))
	}
	for i := range wantMembers {
		if gotMembers[i].key != wantMembers[i].key || compactJSON(t, gotMembers[i].value) != compactJSON(t, wantMembers[i].value) {
			t.Errorf("member %d = %s %s, want %s %s", i, gotMembers[i].key, gotMembers[i].value, wantMembers[i].key, wantMembers[i].value)
		}
	}
	// The backup is not overwritten by later edits.
	if got := readTestFile(t, path+BACKUP_SUFFIX); got != launcherJSONWithExtras {
		t.Fatal("backup was overwritten")
	}
}

func TestJSONLauncherKeepsCRLFAndBOM(t *testing.T) {
	pzPath := t.TempDir()
	path := filepath.Join(pzPath, "ProjectZomboid64.json")
	input := "\xEF\xBB\xBF" + strings.ReplaceAll("{\n\t\"vmArgs\": [\n\t\t\"-Xmx1g\"\n\t]\n}\n", "\n", "\r\n")
	writeTestFile(t, path, input)
	if _, err := patchJSONLauncher(pzPath); err != nil {
		t.Fatal(err)
	}
	got := readTestFile(t, path)
	want := "\xEF\xBB\xBF" + strings.ReplaceAll("{\n\t\"vmArgs\": [\n\t\t\"-agentlib:zbNative\",\n\t\t\"-Xmx1g\"\n\t]\n}\n", "\n", "\r\n")
	if got != want {
		t.Fatalf("got %q, want %q", got, want)
	}
}

func TestJSONLauncherFailedWriteKeepsOriginal(t *testing.T) {
	pzPath := t.TempDir()
	path := filepath.Join(pzPath, "ProjectZomboid64.json")
	writeTestFile(t, path, launcherJSONWithExtras)
	// Let the backup be written, then fail the rename of the main file.
	if err := backupOnce(path, []byte(launcherJSONWithExtras)); err != nil {
		t.Fatal(err)
	}
	failRename(t)

	if _, err := patchJSONLauncher(pzPath); err == nil {
		t.Fatal("expected an error from the failed rename")
	}
	if got := readTestFile(t, path); got != launcherJSONWithExtras {
		t.Fatalf("original changed after a failed write:\n%s", got)
	}
	assertNoTempFiles(t, pzPath)
}

func TestJSONLauncherMissingFileIsNoop(t *testing.T) {
	changed, err := patchJSONLauncher(t.TempDir())
	if err != nil || changed {
		t.Fatalf("patchJSONLauncher(empty dir) = %v, %v", changed, err)
	}
}

// localConfigFixture has a decoy "108600" block outside Apps (and a decoy LaunchOptions in it), quoted braces and
// a // comment, plus a second app.
const localConfigFixture = `"UserLocalConfigStore"
{
	"friends"
	{
		"108600"
		{
			"LaunchOptions"		"decoy -keep"
			"name"		"not { the } app"
		}
	}
	"Software"
	{
		"Valve"
		{
			"Steam"
			{
				// comment with a } brace and "108600"
				"apps"
				{
					"250900"
					{
						"LaunchOptions"		"other { game }"
					}
					"108600"
					{
						"LastPlayed"		"1700000000"
						"cloud"
						{
							"note"		"}{ \"quoted\" }"
						}
%s					}
				}
			}
		}
	}
}
`

func vdfFixture(launchOptionsLine string) string {
	return strings.Replace(localConfigFixture, "%s", launchOptionsLine, 1)
}

func TestEditVDFLaunchOptions(t *testing.T) {
	const optsLine = "\t\t\t\t\t\t\"LaunchOptions\"\t\t\"%s\"\n"
	line := func(v string) string { return strings.Replace(optsLine, "%s", v, 1) }

	tests := []struct {
		name   string
		input  string
		mutate func(string) (string, bool)
		want   string
	}{
		{"add when missing", vdfFixture(""), installAgentLaunchOptions, vdfFixture(line("-agentlib:zbNative --"))},
		{"replace keeps user options", vdfFixture(line("-debug")), installAgentLaunchOptions, vdfFixture(line("-agentlib:zbNative -- -debug"))},
		{"remove hook", vdfFixture(line("-agentlib:zbNative -- -debug")), stripAgentLaunchOptions, vdfFixture(line("-debug"))},
		{"remove only hook leaves empty value", vdfFixture(line("-agentlib:zbNative --")), stripAgentLaunchOptions, vdfFixture(line(""))},
		{"escapes quotes", vdfFixture(line(`-cachedir=\"C:\\A B\"`)), installAgentLaunchOptions, vdfFixture(line(`-agentlib:zbNative -- -cachedir=\"C:\\A B\"`))},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			dir := t.TempDir()
			path := filepath.Join(dir, "localconfig.vdf")
			writeTestFile(t, path, tt.input)

			changed, err := editVDFLaunchOptions(path, tt.mutate)
			if err != nil || !changed {
				t.Fatalf("editVDFLaunchOptions() = %v, %v", changed, err)
			}
			got := readTestFile(t, path)
			if got != tt.want {
				t.Fatalf("got:\n%s\nwant:\n%s", got, tt.want)
			}
			if !strings.Contains(got, `"LaunchOptions"		"decoy -keep"`) || !strings.Contains(got, `"other { game }"`) {
				t.Fatal("decoy block or other app changed")
			}
			if backup := readTestFile(t, path+BACKUP_SUFFIX); backup != tt.input {
				t.Fatal("backup does not hold the original")
			}
			// The file still parses with the reader and shows the new value.
			if _, err := readPZLaunchOptions(path); err != nil {
				t.Fatalf("readPZLaunchOptions() after edit: %v", err)
			}
			assertNoTempFiles(t, dir)
		})
	}
}

func TestEditVDFReadsBackThroughParser(t *testing.T) {
	path := filepath.Join(t.TempDir(), "localconfig.vdf")
	writeTestFile(t, path, vdfFixture("\t\t\t\t\t\t\"LaunchOptions\"\t\t\"-cachedir=\\\"G:\\\\Some Dir\\\" -debug\"\n"))
	if _, err := editVDFLaunchOptions(path, installAgentLaunchOptions); err != nil {
		t.Fatal(err)
	}
	got, err := readPZLaunchOptions(path)
	if err != nil {
		t.Fatal(err)
	}
	if want := `-agentlib:zbNative -- -cachedir="G:\Some Dir" -debug`; got != want {
		t.Fatalf("launch options = %q, want %q", got, want)
	}
}

func TestEditVDFNoChangeWritesNothing(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "localconfig.vdf")
	input := vdfFixture("\t\t\t\t\t\t\"LaunchOptions\"\t\t\"-debug\"\n")
	writeTestFile(t, path, input)
	changed, err := editVDFLaunchOptions(path, stripAgentLaunchOptions)
	if err != nil || changed {
		t.Fatalf("editVDFLaunchOptions() = %v, %v", changed, err)
	}
	if _, err := os.Stat(path + BACKUP_SUFFIX); !os.IsNotExist(err) {
		t.Fatal("backup written although nothing changed")
	}
}

func TestEditVDFAddsMissingAppBlock(t *testing.T) {
	path := filepath.Join(t.TempDir(), "localconfig.vdf")
	input := "\"UserLocalConfigStore\"\r\n{\r\n\t\"Software\"\r\n\t{\r\n\t\t\"Valve\"\r\n\t\t{\r\n\t\t\t\"Steam\"\r\n\t\t\t{\r\n" +
		"\t\t\t\t\"apps\"\r\n\t\t\t\t{\r\n\t\t\t\t}\r\n\t\t\t}\r\n\t\t}\r\n\t}\r\n}\r\n"
	writeTestFile(t, path, input)
	if _, err := editVDFLaunchOptions(path, installAgentLaunchOptions); err != nil {
		t.Fatal(err)
	}
	got := readTestFile(t, path)
	want := strings.Replace(input, "\t\t\t\t{\r\n\t\t\t\t}\r\n",
		"\t\t\t\t{\r\n\t\t\t\t\t\"108600\"\r\n\t\t\t\t\t{\r\n\t\t\t\t\t\t\"LaunchOptions\"\t\t\"-agentlib:zbNative --\"\r\n\t\t\t\t\t}\r\n\t\t\t\t}\r\n", 1)
	if got != want {
		t.Fatalf("got %q\nwant %q", got, want)
	}
	if opts, err := readPZLaunchOptions(path); err != nil || opts != "-agentlib:zbNative --" {
		t.Fatalf("readPZLaunchOptions() = %q, %v", opts, err)
	}
}

func TestEditVDFErrorsWithoutAppsBlock(t *testing.T) {
	path := filepath.Join(t.TempDir(), "localconfig.vdf")
	input := "\"UserLocalConfigStore\"\n{\n\t\"108600\"\n\t{\n\t}\n}\n"
	writeTestFile(t, path, input)
	if _, err := editVDFLaunchOptions(path, installAgentLaunchOptions); err == nil {
		t.Fatal("expected an error")
	}
	if readTestFile(t, path) != input {
		t.Fatal("file changed")
	}
}

func TestEditVDFFailedWriteKeepsOriginal(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "localconfig.vdf")
	input := vdfFixture("")
	writeTestFile(t, path, input)
	if err := backupOnce(path, []byte(input)); err != nil {
		t.Fatal(err)
	}
	failRename(t)
	if _, err := editVDFLaunchOptions(path, installAgentLaunchOptions); err == nil {
		t.Fatal("expected an error from the failed rename")
	}
	if readTestFile(t, path) != input {
		t.Fatal("original changed after a failed write")
	}
	assertNoTempFiles(t, dir)
}

func TestBackupOnceKeepsExistingBackup(t *testing.T) {
	path := filepath.Join(t.TempDir(), "f.txt")
	writeTestFile(t, path+BACKUP_SUFFIX, "first")
	if err := backupOnce(path, []byte("second")); err != nil {
		t.Fatal(err)
	}
	if got := readTestFile(t, path+BACKUP_SUFFIX); got != "first" {
		t.Fatalf("backup = %q, want first", got)
	}
}

func failRename(t *testing.T) {
	t.Helper()
	orig := renameFile
	renameFile = func(string, string) error { return errors.New("simulated rename failure") }
	t.Cleanup(func() { renameFile = orig })
}

func assertNoTempFiles(t *testing.T, dir string) {
	t.Helper()
	matches, _ := filepath.Glob(filepath.Join(dir, "*.krl-tmp-*"))
	if len(matches) != 0 {
		t.Fatalf("temp files left behind: %v", matches)
	}
}

func readTestFile(t *testing.T, path string) string {
	t.Helper()
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	return string(data)
}

func compactJSON(t *testing.T, raw []byte) string {
	t.Helper()
	var buf bytes.Buffer
	if err := json.Compact(&buf, raw); err != nil {
		t.Fatal(err)
	}
	return buf.String()
}
