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
	SHA256         string `json:"sha256"`
	OriginalSHA256 string `json:"original_sha256,omitempty"`
	Filename       string `json:"filename"`
	RelativePath   string `json:"relative_path"`
	StoredPath     string `json:"stored_path"`
	Size           int64  `json:"size"`
	MimeType       string `json:"mime_type"`
	ModifiedAt     int64  `json:"modified_at"`
	BackedUpAt     int64  `json:"backed_up_at"`
}

type UploadSession struct {
	UploadID       string `json:"upload_id"`
	SHA256         string `json:"sha256"`
	OriginalSHA256 string `json:"original_sha256,omitempty"`
	Filename       string `json:"filename"`
	RelativePath   string `json:"relative_path"`
	Size           int64  `json:"size"`
	MimeType       string `json:"mime_type"`
	ModifiedAt     int64  `json:"modified_at"`
	Offset         int64  `json:"offset"`
	CreatedAt      int64  `json:"created_at"`
	UpdatedAt      int64  `json:"updated_at"`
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
	mu                  sync.RWMutex
	dataDir             string
	mediaDir            string
	metaDir             string
	uploadsDir          string
	indexPath           string
	filesByHash         map[string]BackedUpFile
	hashByOriginal      map[string]string
	sessions            map[string]*UploadSession
	sessionByHash       map[string]string
	sessionLocks        map[string]*sync.Mutex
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
		dataDir:        absDir,
		mediaDir:       mediaDir,
		metaDir:        metaDir,
		uploadsDir:     uploadsDir,
		indexPath:      filepath.Join(metaDir, "index.json"),
		filesByHash:    make(map[string]BackedUpFile),
		hashByOriginal: make(map[string]string),
		sessions:       make(map[string]*UploadSession),
		sessionByHash:  make(map[string]string),
		sessionLocks:   make(map[string]*sync.Mutex),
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
		for h, f := range s.filesByHash {
			if f.OriginalSHA256 != "" {
				s.hashByOriginal[strings.ToLower(f.OriginalSHA256)] = h
			}
		}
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

func (s *Store) lookupFileLocked(h string) (BackedUpFile, bool) {
	if f, ok := s.filesByHash[h]; ok {
		fullPath := filepath.Join(s.mediaDir, filepath.FromSlash(f.StoredPath))
		if _, err := os.Stat(fullPath); err == nil {
			return f, true
		}
	}
	if mappedHash, ok := s.hashByOriginal[h]; ok {
		if f, exists := s.filesByHash[mappedHash]; exists {
			fullPath := filepath.Join(s.mediaDir, filepath.FromSlash(f.StoredPath))
			if _, err := os.Stat(fullPath); err == nil {
				return f, true
			}
		}
	}
	return BackedUpFile{}, false
}

func (s *Store) getSessionLockLocked(uploadID string) *sync.Mutex {
	l, ok := s.sessionLocks[uploadID]
	if !ok {
		l = &sync.Mutex{}
		s.sessionLocks[uploadID] = l
	}
	return l
}

func (s *Store) LookupHash(hash string) (BackedUpFile, bool, *UploadSession) {
	s.mu.RLock()
	defer s.mu.RUnlock()

	h := strings.ToLower(strings.TrimSpace(hash))
	if f, ok := s.lookupFileLocked(h); ok {
		return f, true, nil
	}
	if id, ok := s.sessionByHash[h]; ok {
		if sess, exists := s.sessions[id]; exists {
			cp := *sess
			return BackedUpFile{}, false, &cp
		}
	}
	return BackedUpFile{}, false, nil
}

func (s *Store) CreateOrResumeUpload(hash, originalHash, filename, relPath string, size int64, mimeType string, modifiedAt int64) (status string, file *BackedUpFile, session *UploadSession, err error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	h := strings.ToLower(strings.TrimSpace(hash))
	origH := strings.ToLower(strings.TrimSpace(originalHash))

	if existing, ok := s.lookupFileLocked(h); ok {
		cp := existing
		return "already_exists", &cp, nil, nil
	}
	if origH != "" {
		if existing, ok := s.lookupFileLocked(origH); ok {
			cp := existing
			return "already_exists", &cp, nil, nil
		}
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
		UploadID:       uploadID,
		SHA256:         h,
		OriginalSHA256: origH,
		Filename:       sanitizeFilename(filename),
		RelativePath:   sanitizeRelativePath(relPath),
		Size:           size,
		MimeType:       mimeType,
		ModifiedAt:     modifiedAt,
		Offset:         0,
		CreatedAt:      now,
		UpdatedAt:      now,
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
	s.sessionLocks[uploadID] = &sync.Mutex{}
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
	cp := *sess
	if info, err := os.Stat(s.partPath(uploadID)); err == nil {
		cp.Offset = info.Size()
	}
	return &cp, nil
}

func (s *Store) AppendChunk(uploadID string, clientOffset int64, body io.Reader) (newOffset int64, completedFile *BackedUpFile, err error) {
	s.mu.Lock()
	sessPtr, ok := s.sessions[uploadID]
	if !ok {
		s.mu.Unlock()
		return 0, nil, ErrNotFound
	}
	sessLock := s.getSessionLockLocked(uploadID)
	sessCopy := *sessPtr
	s.mu.Unlock()

	// Serialize writes only for this specific upload so concurrent uploads stream in parallel
	sessLock.Lock()
	defer sessLock.Unlock()

	partPath := s.partPath(uploadID)
	currentOffset := int64(0)
	if info, statErr := os.Stat(partPath); statErr == nil {
		currentOffset = info.Size()
	}

	if clientOffset != currentOffset {
		return currentOffset, nil, &OffsetMismatchError{Expected: currentOffset, Received: clientOffset}
	}

	remaining := sessCopy.Size - currentOffset
	f, err := os.OpenFile(partPath, os.O_CREATE|os.O_WRONLY|os.O_APPEND, 0o644)
	if err != nil {
		return currentOffset, nil, err
	}

	limited := io.LimitReader(body, remaining+1)
	written, copyErr := io.Copy(f, limited)
	syncErr := f.Sync()
	closeErr := f.Close()

	if copyErr != nil {
		if info, statErr := os.Stat(partPath); statErr == nil {
			s.mu.Lock()
			if live, exists := s.sessions[uploadID]; exists {
				live.Offset = info.Size()
				live.UpdatedAt = time.Now().Unix()
				_ = s.saveSessionLocked(live)
			}
			s.mu.Unlock()
			return info.Size(), nil, copyErr
		}
		return currentOffset, nil, copyErr
	}
	if closeErr != nil {
		return currentOffset, nil, closeErr
	}
	_ = syncErr

	if written > remaining {
		_ = os.Truncate(partPath, currentOffset)
		return currentOffset, nil, ErrSizeExceeded
	}

	newOffset = currentOffset + written
	if newOffset < sessCopy.Size {
		s.mu.Lock()
		if live, exists := s.sessions[uploadID]; exists {
			live.Offset = newOffset
			live.UpdatedAt = time.Now().Unix()
			_ = s.saveSessionLocked(live)
		}
		s.mu.Unlock()
		return newOffset, nil, nil
	}

	// Upload complete! Verify SHA-256 hash outside global store lock
	actualHash, hashErr := hashFile(partPath)
	if hashErr != nil {
		return newOffset, nil, hashErr
	}
	if sessCopy.SHA256 != "" && actualHash != sessCopy.SHA256 {
		_ = os.Remove(partPath)
		_ = os.Remove(s.sessionMetaPath(uploadID))
		s.mu.Lock()
		delete(s.sessions, uploadID)
		delete(s.sessionLocks, uploadID)
		delete(s.sessionByHash, sessCopy.SHA256)
		s.mu.Unlock()
		return 0, nil, fmt.Errorf("%w: expected %s got %s", ErrHashMismatch, sessCopy.SHA256, actualHash)
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	storedRelPath, finalFullPath, moveErr := s.finalizeFileLocked(&sessCopy, partPath, actualHash)
	if moveErr != nil {
		return newOffset, nil, moveErr
	}

	if sessCopy.ModifiedAt > 0 {
		mtime := time.Unix(sessCopy.ModifiedAt, 0)
		_ = os.Chtimes(finalFullPath, mtime, mtime)
	}

	record := BackedUpFile{
		SHA256:         actualHash,
		OriginalSHA256: sessCopy.OriginalSHA256,
		Filename:       sessCopy.Filename,
		RelativePath:   sessCopy.RelativePath,
		StoredPath:     filepath.ToSlash(storedRelPath),
		Size:           sessCopy.Size,
		MimeType:       sessCopy.MimeType,
		ModifiedAt:     sessCopy.ModifiedAt,
		BackedUpAt:     time.Now().Unix(),
	}
	s.filesByHash[actualHash] = record
	if sessCopy.OriginalSHA256 != "" {
		s.hashByOriginal[sessCopy.OriginalSHA256] = actualHash
	}
	_ = s.saveIndexLocked()

	_ = os.Remove(s.sessionMetaPath(uploadID))
	delete(s.sessions, uploadID)
	delete(s.sessionLocks, uploadID)
	delete(s.sessionByHash, sessCopy.SHA256)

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
