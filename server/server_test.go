package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"testing"
)

func TestResumableUploadAndDeduplication(t *testing.T) {
	tmpDir := t.TempDir()
	store, err := NewStore(tmpDir)
	if err != nil {
		t.Fatalf("NewStore: %v", err)
	}
	srv := NewServer(store, "secret-token")
	ts := httptest.NewServer(srv)
	defer ts.Close()

	// 1. Unauthorized request should fail
	resp, err := http.Get(ts.URL + "/api/v1/health")
	if err != nil {
		t.Fatalf("health req: %v", err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401, got %d", resp.StatusCode)
	}

	// Prepare test media payload (simulate a photo/video split into 3 chunks)
	payload := bytes.Repeat([]byte("OmniBackupMediaChunkData!"), 100)
	sum := sha256.Sum256(payload)
	hash := hex.EncodeToString(sum[:])

	authReq := func(method, path string, body []byte) *http.Request {
		req, _ := http.NewRequest(method, ts.URL+path, bytes.NewReader(body))
		req.Header.Set("Authorization", "Bearer secret-token")
		return req
	}

	// 2. Create upload session
	createBody, _ := json.Marshal(map[string]any{
		"sha256":        hash,
		"filename":      "IMG_20261209_001.jpg",
		"relative_path": "WhatsApp/Media/WhatsApp Images",
		"size":          len(payload),
		"mime_type":     "image/jpeg",
		"modified_at":   1700000000,
	})
	resp, err = http.DefaultClient.Do(authReq(http.MethodPost, "/api/v1/uploads", createBody))
	if err != nil {
		t.Fatalf("create upload: %v", err)
	}
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("expected 201, got %d", resp.StatusCode)
	}
	var createRes struct {
		Status   string `json:"status"`
		UploadID string `json:"upload_id"`
		Offset   int64  `json:"offset"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&createRes)
	resp.Body.Close()
	if createRes.UploadID == "" || createRes.Offset != 0 {
		t.Fatalf("unexpected create response: %+v", createRes)
	}

	// 3. Upload first chunk (bytes 0..1000)
	req := authReq(http.MethodPatch, "/api/v1/uploads/"+createRes.UploadID, payload[:1000])
	req.Header.Set("Upload-Offset", "0")
	resp, err = http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("chunk 1: %v", err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK || resp.Header.Get("Upload-Offset") != "1000" {
		t.Fatalf("chunk 1 failed: status=%d offset=%s", resp.StatusCode, resp.Header.Get("Upload-Offset"))
	}

	// 4. Simulate interruption & resume: re-request POST /api/v1/uploads with same hash
	resp, err = http.DefaultClient.Do(authReq(http.MethodPost, "/api/v1/uploads", createBody))
	if err != nil {
		t.Fatalf("resume lookup: %v", err)
	}
	var resumeRes struct {
		Status   string `json:"status"`
		UploadID string `json:"upload_id"`
		Offset   int64  `json:"offset"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&resumeRes)
	resp.Body.Close()
	if resumeRes.Status != "resuming" || resumeRes.UploadID != createRes.UploadID || resumeRes.Offset != 1000 {
		t.Fatalf("expected resuming at 1000, got %+v", resumeRes)
	}

	// 5. Wrong offset should return 409 Conflict with expected Upload-Offset
	req = authReq(http.MethodPatch, "/api/v1/uploads/"+createRes.UploadID, payload[500:1200])
	req.Header.Set("Upload-Offset", "500")
	resp, err = http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("wrong offset: %v", err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusConflict || resp.Header.Get("Upload-Offset") != "1000" {
		t.Fatalf("expected 409 with offset 1000, got %d / %s", resp.StatusCode, resp.Header.Get("Upload-Offset"))
	}

	// 6. Upload remaining bytes from offset 1000 to end
	req = authReq(http.MethodPatch, "/api/v1/uploads/"+createRes.UploadID, payload[1000:])
	req.Header.Set("Upload-Offset", strconv.Itoa(1000))
	resp, err = http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("final chunk: %v", err)
	}
	var finalRes struct {
		Status     string `json:"status"`
		StoredPath string `json:"stored_path"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&finalRes)
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK || finalRes.Status != "completed" {
		t.Fatalf("expected completed, got %d / %+v", resp.StatusCode, finalRes)
	}

	// Verify file exists on disk with exact original content
	savedPath := filepath.Join(tmpDir, "media", filepath.FromSlash(finalRes.StoredPath))
	savedBytes, err := os.ReadFile(savedPath)
	if err != nil {
		t.Fatalf("read saved file: %v", err)
	}
	if !bytes.Equal(savedBytes, payload) {
		t.Fatalf("saved file content mismatch")
	}

	// 7. Deduplication check: /api/v1/check should report backed_up
	checkBody, _ := json.Marshal(map[string]any{"hashes": []string{hash, "deadbeef"}})
	resp, err = http.DefaultClient.Do(authReq(http.MethodPost, "/api/v1/check", checkBody))
	if err != nil {
		t.Fatalf("check: %v", err)
	}
	var checkRes struct {
		Results []checkItemStatus `json:"results"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&checkRes)
	resp.Body.Close()
	if len(checkRes.Results) != 2 || checkRes.Results[0].Status != "backed_up" || checkRes.Results[1].Status != "missing" {
		t.Fatalf("unexpected check results: %+v", checkRes.Results)
	}

	// 8. Re-uploading the same file should return already_exists immediately
	resp, err = http.DefaultClient.Do(authReq(http.MethodPost, "/api/v1/uploads", createBody))
	if err != nil {
		t.Fatalf("dedup upload: %v", err)
	}
	var dedupRes struct {
		Status string `json:"status"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&dedupRes)
	resp.Body.Close()
	if dedupRes.Status != "already_exists" {
		t.Fatalf("expected already_exists, got %s", dedupRes.Status)
	}
}

func TestTranscodedOriginalHashDeduplication(t *testing.T) {
	tmpDir := t.TempDir()
	store, err := NewStore(tmpDir)
	if err != nil {
		t.Fatalf("NewStore: %v", err)
	}
	srv := NewServer(store, "tok")
	ts := httptest.NewServer(srv)
	defer ts.Close()

	origHash := "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	transcoded := []byte("smaller-transcoded-h264-video-stream")
	tSum := sha256.Sum256(transcoded)
	tHash := hex.EncodeToString(tSum[:])

	authReq := func(method, path string, body []byte) *http.Request {
		req, _ := http.NewRequest(method, ts.URL+path, bytes.NewReader(body))
		req.Header.Set("Authorization", "Bearer tok")
		return req
	}

	createBody, _ := json.Marshal(map[string]any{
		"sha256":          tHash,
		"original_sha256": origHash,
		"filename":        "VID_20261209_1080p.mp4",
		"relative_path":   "DCIM/Camera",
		"size":            len(transcoded),
		"mime_type":       "video/mp4",
		"modified_at":     1700000000,
	})
	resp, err := http.DefaultClient.Do(authReq(http.MethodPost, "/api/v1/uploads", createBody))
	if err != nil {
		t.Fatalf("create: %v", err)
	}
	var createRes struct {
		UploadID string `json:"upload_id"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&createRes)
	resp.Body.Close()

	req := authReq(http.MethodPatch, "/api/v1/uploads/"+createRes.UploadID, transcoded)
	req.Header.Set("Upload-Offset", "0")
	resp, err = http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("patch: %v", err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200, got %d", resp.StatusCode)
	}

	// Checking the ORIGINAL phone video hash must now return backed_up!
	checkBody, _ := json.Marshal(map[string]any{"hashes": []string{origHash, tHash}})
	resp, err = http.DefaultClient.Do(authReq(http.MethodPost, "/api/v1/check", checkBody))
	if err != nil {
		t.Fatalf("check: %v", err)
	}
	var checkRes struct {
		Results []checkItemStatus `json:"results"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&checkRes)
	resp.Body.Close()
	if len(checkRes.Results) != 2 || checkRes.Results[0].Status != "backed_up" || checkRes.Results[1].Status != "backed_up" {
		t.Fatalf("expected both original and transcoded hashes backed_up, got %+v", checkRes.Results)
	}
}
