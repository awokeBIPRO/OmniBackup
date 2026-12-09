package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

var (
	ErrNotFound       = errors.New("not found")
	ErrOffsetMismatch = errors.New("upload offset mismatch")
	ErrHashMismatch   = errors.New("sha256 hash mismatch")
	ErrSizeExceeded   = errors.New("upload exceeds declared size")
)

type BackedUpFile struct {
	SHA256       string `json:"sha256"`
	Filename     string `json:"filename"`
	RelativePath string `json:"relative_path"`
	StoredPath   string `json:"stored_path"`
	Size         int64  `json:"size"`
	MimeType     string `json:"mime_type"`
	ModifiedAt   int64  `json:"modified_at"`
	BackedUpAt   int64  `json:"backed_up_at"`
}

type UploadSession struct {
	UploadID     string `json:"upload_id"`
	SHA256       string `json:"sha256"`
	Filename     string `json:"filename"`
	RelativePath string `json:"relative_path"`
	Size         int64  `json:"size"`
	MimeType     string `json:"mime_type"`
	ModifiedAt   int64  `json:"modified_at"`
	Offset       int64  `json:"offset"`
	CreatedAt    int64  `json:"created_at"`
	UpdatedAt    int64  `json:"updated_at"`
}

type OffsetMismatchError struct {
	Expected int64
	Received int64
}

func (e *OffsetMismatchError) Error() string {
	return fmt.Sprintf("offset mismatch: server has %d bytes, client sent %d", e.Expected, e.Received)
}

func (e *OffsetMismatchError) Unwrap() error {
	return ErrOffsetMismatch
}

type indexData struct {
	Files map[string]BackedUpFile `json:"files"`
}

type Store struct {
	mu          sync.RWMutex
	dataDir     string
	mediaDir    string
	metaDir     string
	uploadsDir  string
	indexPath   string
	filesByHash map[string]BackedUpFile
	sessions    map[string]*UploadSession
	sessionByHash map[string]string
}

func NewStore(dataDir string) (*Store, error) {
	absDir, err := filepath.Abs(dataDir)
	if err != nil {
		return nil, err
	}
	mediaDir := filepath.Join(absDir, "media")
	metaDir := filepath.Join(absDir, ".omnibackup")
	uploadsDir := filepath.Join(metaDir, "uploads")

	for _, dir := range []string{mediaDir, metaDir, uploadsDir} {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			return nil, fmt.Errorf("create dir %s: %w", dir, err)
		}
	}

	s := &Store{
		dataDir:       absDir,
		mediaDir:      mediaDir,
		metaDir:       metaDir,
		uploadsDir:    uploadsDir,
		indexPath:     filepath.Join(metaDir, "index.json"),
		filesByHash:   make(map[string]BackedUpFile),
		sessions:      make(map[string]*UploadSession),
		sessionByHash: make(map[string]string),
	}

	if err := s.loadIndex(); err != nil {
		return nil, err
	}
	if err := s.loadSessions(); err != nil {
		return nil, err
	}

	return s, nil
}

func (s *Store) loadIndex() error {
	raw, err := os.ReadFile(s.indexPath)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return fmt.Errorf("read index: %w", err)
	}
	var idx indexData
	if err := json.Unmarshal(raw, &idx); err != nil {
		return fmt.Errorf("parse index: %w", err)
	}
	if idx.Files != nil {
		s.filesByHash = idx.Files
	}
	return nil
}

func (s *Store) saveIndexLocked() error {
	idx := indexData{Files: s.filesByHash}
	raw, err := json.MarshalIndent(idx, "", "  ")
	if err != nil {
		return err
	}
	tmpPath := s.indexPath + ".tmp"
	if err := os.WriteFile(tmpPath, raw, 0o644); err != nil {
		return err
	}
	return os.Rename(tmpPath, s.indexPath)
}

func (s *Store) loadSessions() error {
	entries, err := os.ReadDir(s.uploadsDir)
	if err != nil {
		return err
	}
	for _, entry := range entries {
		if entry.IsDir() || !strings.HasSuffix(entry.Name(), ".json") {
			continue
		}
		metaPath := filepath.Join(s.uploadsDir, entry.Name())
		raw, err := os.ReadFile(metaPath)
		if err != nil {
			continue
		}
		var sess UploadSession
		if err := json.Unmarshal(raw, &sess); err != nil {
			continue
		}
		partPath := s.partPath(sess.UploadID)
		if info, err := os.Stat(partPath); err == nil {
			sess.Offset = info.Size()
		} else {
			sess.Offset = 0
		}
		s.sessions[sess.UploadID] = &sess
		if sess.SHA256 != "" {
			s.sessionByHash[sess.SHA256] = sess.UploadID
		}
	}
	return nil
}

func (s *Store) sessionMetaPath(uploadID string) string {
	return filepath.Join(s.uploadsDir, uploadID+".json")
}

func (s *Store) partPath(uploadID string) string {
	return filepath.Join(s.uploadsDir, uploadID+".part")
}

func (s *Store) saveSessionLocked(sess *UploadSession) error {
	raw, err := json.MarshalIndent(sess, "", "  ")
	if err != nil {
		return err
	}
	tmpPath := s.sessionMetaPath(sess.UploadID) + ".tmp"
	if err := os.WriteFile(tmpPath, raw, 0o644); err != nil {
		return err
	}
	return os.Rename(tmpPath, s.sessionMetaPath(sess.UploadID))
}

func (s *Store) LookupHash(hash string) (BackedUpFile, bool, *UploadSession) {
	s.mu.RLock()
	defer s.mu.RUnlock()

	h := strings.ToLower(strings.TrimSpace(hash))
	if f, ok := s.filesByHash[h]; ok {
		// Verify file still exists on disk
		fullPath := filepath.Join(s.mediaDir, filepath.FromSlash(f.StoredPath))
		if _, err := os.Stat(fullPath); err == nil {
			return f, true, nil
		}
	}
	if id, ok := s.sessionByHash[h]; ok {
		if sess, exists := s.sessions[id]; exists {
			cp := *sess
			return BackedUpFile{}, false, &cp
		}
	}
	return BackedUpFile{}, false, nil
}

func (s *Store) CreateOrResumeUpload(hash, filename, relPath string, size int64, mimeType string, modifiedAt int64) (status string, file *BackedUpFile, session *UploadSession, err error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	h := strings.ToLower(strings.TrimSpace(hash))
	if existing, ok := s.filesByHash[h]; ok {
		fullPath := filepath.Join(s.mediaDir, filepath.FromSlash(existing.StoredPath))
		if _, statErr := os.Stat(fullPath); statErr == nil {
			cp := existing
			return "already_exists", &cp, nil, nil
		}
		delete(s.filesByHash, h)
	}

	if existingID, ok := s.sessionByHash[h]; ok {
		if sess, exists := s.sessions[existingID]; exists {
			if info, statErr := os.Stat(s.partPath(existingID)); statErr == nil {
				sess.Offset = info.Size()
			} else {
				sess.Offset = 0
			}
			sess.UpdatedAt = time.Now().Unix()
			_ = s.saveSessionLocked(sess)
			cp := *sess
			return "resuming", nil, &cp, nil
		}
		delete(s.sessionByHash, h)
	}

	uploadID := generateID()
	now := time.Now().Unix()
	sess := &UploadSession{
		UploadID:     uploadID,
		SHA256:       h,
		Filename:     sanitizeFilename(filename),
		RelativePath: sanitizeRelativePath(relPath),
		Size:         size,
		MimeType:     mimeType,
		ModifiedAt:   modifiedAt,
		Offset:       0,
		CreatedAt:    now,
		UpdatedAt:    now,
	}

	// Touch empty .part file
	f, err := os.OpenFile(s.partPath(uploadID), os.O_CREATE|os.O_WRONLY, 0o644)
	if err != nil {
		return "", nil, nil, err
	}
	_ = f.Close()

	if err := s.saveSessionLocked(sess); err != nil {
		return "", nil, nil, err
	}

	s.sessions[uploadID] = sess
	if h != "" {
		s.sessionByHash[h] = uploadID
	}

	cp := *sess
	return "created", nil, &cp, nil
}

func (s *Store) GetSession(uploadID string) (*UploadSession, error) {
	s.mu.RLock()
	defer s.mu.RUnlock()

	sess, ok := s.sessions[uploadID]
	if !ok {
		return nil, ErrNotFound
	}
	if info, err := os.Stat(s.partPath(uploadID)); err == nil {
		sess.Offset = info.Size()
	}
	cp := *sess
	return &cp, nil
}

func (s *Store) AppendChunk(uploadID string, clientOffset int64, body io.Reader) (newOffset int64, completedFile *BackedUpFile, err error) {
	s.mu.Lock()
	sess, ok := s.sessions[uploadID]
	if !ok {
		s.mu.Unlock()
		return 0, nil, ErrNotFound
	}
	partPath := s.partPath(uploadID)
	currentOffset := int64(0)
	if info, statErr := os.Stat(partPath); statErr == nil {
		currentOffset = info.Size()
	}
	sess.Offset = currentOffset

	if clientOffset != currentOffset {
		s.mu.Unlock()
		return currentOffset, nil, &OffsetMismatchError{Expected: currentOffset, Received: clientOffset}
	}

	remaining := sess.Size - currentOffset
	f, err := os.OpenFile(partPath, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o644)
	if err != nil {
		s.mu.Unlock()
		return currentOffset, nil, err
	}

	// Copy chunk while holding lock for this upload (serializes writes to the same upload)
	// Limit read to remaining + 1 to detect overflow
	limited := io.LimitReader(body, remaining+1)
	written, copyErr := io.Copy(f, limited)
	syncErr := f.Sync()
	closeErr := f.Close()

	if copyErr != nil {
		// Keep whatever bytes were safely written so client can resume from actual disk size!
		if info, statErr := os.Stat(partPath); statErr == nil {
			sess.Offset = info.Size()
			sess.UpdatedAt = time.Now().Unix()
			_ = s.saveSessionLocked(sess)
		}
		s.mu.Unlock()
		return sess.Offset, nil, copyErr
	}
	if closeErr != nil {
		s.mu.Unlock()
		return currentOffset, nil, closeErr
	}
	_ = syncErr

	if written > remaining {
		// Truncate back to previous offset
		_ = os.Truncate(partPath, currentOffset)
		s.mu.Unlock()
		return currentOffset, nil, ErrSizeExceeded
	}

	newOffset = currentOffset + written
	sess.Offset = newOffset
	sess.UpdatedAt = time.Now().Unix()

	if newOffset < sess.Size {
		_ = s.saveSessionLocked(sess)
		s.mu.Unlock()
		return newOffset, nil, nil
	}

	// Upload complete! Verify SHA-256 hash
	actualHash, hashErr := hashFile(partPath)
	if hashErr != nil {
		s.mu.Unlock()
		return newOffset, nil, hashErr
	}
	if sess.SHA256 != "" && actualHash != sess.SHA256 {
		// Corrupted upload: remove part file so client can re-upload cleanly
		_ = os.Remove(partPath)
		_ = os.Remove(s.sessionMetaPath(uploadID))
		delete(s.sessions, uploadID)
		delete(s.sessionByHash, sess.SHA256)
		s.mu.Unlock()
		return 0, nil, fmt.Errorf("%w: expected %s got %s", ErrHashMismatch, sess.SHA256, actualHash)
	}

	// Move to final destination preserving relative folder hierarchy
	storedRelPath, finalFullPath, moveErr := s.finalizeFileLocked(sess, partPath, actualHash)
	if moveErr != nil {
		s.mu.Unlock()
		return newOffset, nil, moveErr
	}

	// Preserve original modification timestamp if provided
	if sess.ModifiedAt > 0 {
		mtime := time.Unix(sess.ModifiedAt, 0)
		_ = os.Chtimes(finalFullPath, mtime, mtime)
	}

	record := BackedUpFile{
		SHA256:       actualHash,
		Filename:     sess.Filename,
		RelativePath: sess.RelativePath,
		StoredPath:   filepath.ToSlash(storedRelPath),
		Size:         sess.Size,
		MimeType:     sess.MimeType,
		ModifiedAt:   sess.ModifiedAt,
		BackedUpAt:   time.Now().Unix(),
	}
	s.filesByHash[actualHash] = record
	_ = s.saveIndexLocked()

	// Clean up upload session metadata
	_ = os.Remove(s.sessionMetaPath(uploadID))
	delete(s.sessions, uploadID)
	delete(s.sessionByHash, sess.SHA256)

	s.mu.Unlock()
	return newOffset, &record, nil
}

func (s *Store) finalizeFileLocked(sess *UploadSession, partPath, actualHash string) (string, string, error) {
	relDir := sanitizeRelativePath(sess.RelativePath)
	targetDir := filepath.Join(s.mediaDir, filepath.FromSlash(relDir))
	if err := os.MkdirAll(targetDir, 0o755); err != nil {
		return "", "", err
	}

	filename := sanitizeFilename(sess.Filename)
	candidate := filepath.Join(targetDir, filename)

	// Avoid overwriting a different file with the same name
	if _, err := os.Stat(candidate); err == nil {
		ext := filepath.Ext(filename)
		base := strings.TrimSuffix(filename, ext)
		shortHash := actualHash
		if len(shortHash) > 8 {
			shortHash = shortHash[:8]
		}
		filename = fmt.Sprintf("%s_%s%s", base, shortHash, ext)
		candidate = filepath.Join(targetDir, filename)
	}

	if err := os.Rename(partPath, candidate); err != nil {
		return "", "", err
	}

	storedRel, err := filepath.Rel(s.mediaDir, candidate)
	if err != nil {
		storedRel = filepath.Join(relDir, filename)
	}
	return storedRel, candidate, nil
}

func (s *Store) CancelUpload(uploadID string) error {
	s.mu.Lock()
	defer s.mu.Unlock()

	sess, ok := s.sessions[uploadID]
	if !ok {
		return ErrNotFound
	}
	_ = os.Remove(s.partPath(uploadID))
	_ = os.Remove(s.sessionMetaPath(uploadID))
	delete(s.sessions, uploadID)
	if sess.SHA256 != "" {
		delete(s.sessionByHash, sess.SHA256)
	}
	return nil
}

func (s *Store) ListFiles(limit, offset int) ([]BackedUpFile, int) {
	s.mu.RLock()
	defer s.mu.RUnlock()

	all := make([]BackedUpFile, 0, len(s.filesByHash))
	for _, f := range s.filesByHash {
		all = append(all, f)
	}
	sort.Slice(all, func(i, j int) bool {
		return all[i].BackedUpAt > all[j].BackedUpAt
	})

	total := len(all)
	if offset >= total {
		return []BackedUpFile{}, total
	}
	end := offset + limit
	if limit <= 0 || end > total {
		end = total
	}
	return all[offset:end], total
}

type StorageStats struct {
	TotalFiles     int   `json:"total_files"`
	TotalBytes     int64 `json:"total_bytes"`
	ActiveUploads  int   `json:"active_uploads"`
}

func (s *Store) Stats() StorageStats {
	s.mu.RLock()
	defer s.mu.RUnlock()

	var totalBytes int64
	for _, f := range s.filesByHash {
		totalBytes += f.Size
	}
	return StorageStats{
		TotalFiles:    len(s.filesByHash),
		TotalBytes:    totalBytes,
		ActiveUploads: len(s.sessions),
	}
}

func hashFile(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()

	h := sha256.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

func generateID() string {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func sanitizeRelativePath(rel string) string {
	rel = strings.ReplaceAll(rel, "\\", "/")
	rel = strings.Trim(rel, "/")
	if rel == "" {
		return "Unsorted"
	}
	parts := strings.Split(rel, "/")
	cleanParts := make([]string, 0, len(parts))
	for _, p := range parts {
		p = strings.TrimSpace(p)
		if p == "" || p == "." || p == ".." {
			continue
		}
		cleanParts = append(cleanParts, p)
	}
	if len(cleanParts) == 0 {
		return "Unsorted"
	}
	return strings.Join(cleanParts, "/")
}

func sanitizeFilename(name string) string {
	name = filepath.Base(strings.ReplaceAll(name, "\\", "/"))
	name = strings.TrimSpace(name)
	if name == "" || name == "." || name == ".." || name == "/" {
		return fmt.Sprintf("media_%d.bin", time.Now().UnixNano())
	}
	return name
}
