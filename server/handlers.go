package main

import (
	"crypto/subtle"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"strconv"
	"strings"
)

const ServerVersion = "1.0.0"

type Server struct {
	store  *Store
	apiKey string
	mux    *http.ServeMux
}

func NewServer(store *Store, apiKey string) *Server {
	s := &Server{
		store:  store,
		apiKey: strings.TrimSpace(apiKey),
		mux:    http.NewServeMux(),
	}
	s.routes()
	return s
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	s.mux.ServeHTTP(w, r)
}

func (s *Server) routes() {
	s.mux.HandleFunc("GET /api/v1/health", s.withAuth(s.handleHealth))
	s.mux.HandleFunc("GET /api/v1/stats", s.withAuth(s.handleStats))
	s.mux.HandleFunc("GET /api/v1/files", s.withAuth(s.handleListFiles))
	s.mux.HandleFunc("POST /api/v1/check", s.withAuth(s.handleCheck))
	s.mux.HandleFunc("POST /api/v1/uploads", s.withAuth(s.handleCreateUpload))
	s.mux.HandleFunc("HEAD /api/v1/uploads/{id}", s.withAuth(s.handleHeadUpload))
	s.mux.HandleFunc("PATCH /api/v1/uploads/{id}", s.withAuth(s.handlePatchUpload))
	s.mux.HandleFunc("DELETE /api/v1/uploads/{id}", s.withAuth(s.handleDeleteUpload))
}

func (s *Server) withAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if s.apiKey != "" {
			auth := r.Header.Get("Authorization")
			const prefix = "Bearer "
			if !strings.HasPrefix(auth, prefix) {
				writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "missing bearer token"})
				return
			}
			token := strings.TrimSpace(strings.TrimPrefix(auth, prefix))
			if subtle.ConstantTimeCompare([]byte(token), []byte(s.apiKey)) != 1 {
				writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "invalid api key"})
				return
			}
		}
		next(w, r)
	}
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	stats := s.store.Stats()
	writeJSON(w, http.StatusOK, map[string]any{
		"status":         "ok",
		"version":        ServerVersion,
		"total_files":    stats.TotalFiles,
		"total_bytes":    stats.TotalBytes,
		"active_uploads": stats.ActiveUploads,
	})
}

func (s *Server) handleStats(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, s.store.Stats())
}

func (s *Server) handleListFiles(w http.ResponseWriter, r *http.Request) {
	limit := parseIntQuery(r, "limit", 100)
	offset := parseIntQuery(r, "offset", 0)
	files, total := s.store.ListFiles(limit, offset)
	writeJSON(w, http.StatusOK, map[string]any{
		"files":  files,
		"total":  total,
		"limit":  limit,
		"offset": offset,
	})
}

type checkRequest struct {
	Hashes []string `json:"hashes"`
}

type checkItemStatus struct {
	SHA256     string `json:"sha256"`
	Status     string `json:"status"` // "backed_up", "partial", "missing"
	StoredPath string `json:"stored_path,omitempty"`
	UploadID   string `json:"upload_id,omitempty"`
	Offset     int64  `json:"offset,omitempty"`
}

func (s *Server) handleCheck(w http.ResponseWriter, r *http.Request) {
	var req checkRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json body"})
		return
	}

	results := make([]checkItemStatus, 0, len(req.Hashes))
	for _, h := range req.Hashes {
		file, exists, sess := s.store.LookupHash(h)
		switch {
		case exists:
			results = append(results, checkItemStatus{
				SHA256:     h,
				Status:     "backed_up",
				StoredPath: file.StoredPath,
			})
		case sess != nil:
			results = append(results, checkItemStatus{
				SHA256:   h,
				Status:   "partial",
				UploadID: sess.UploadID,
				Offset:   sess.Offset,
			})
		default:
			results = append(results, checkItemStatus{
				SHA256: h,
				Status: "missing",
			})
		}
	}

	writeJSON(w, http.StatusOK, map[string]any{"results": results})
}

type createUploadRequest struct {
	SHA256         string `json:"sha256"`
	OriginalSHA256 string `json:"original_sha256,omitempty"`
	Filename       string `json:"filename"`
	RelativePath   string `json:"relative_path"`
	Size           int64  `json:"size"`
	MimeType       string `json:"mime_type"`
	ModifiedAt     int64  `json:"modified_at"`
}

func (s *Server) handleCreateUpload(w http.ResponseWriter, r *http.Request) {
	var req createUploadRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid json body"})
		return
	}
	if req.Filename == "" || req.Size < 0 {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "filename and non-negative size are required"})
		return
	}

	status, file, sess, err := s.store.CreateOrResumeUpload(
		req.SHA256,
		req.OriginalSHA256,
		req.Filename,
		req.RelativePath,
		req.Size,
		req.MimeType,
		req.ModifiedAt,
	)
	if err != nil {
		log.Printf("create upload error: %v", err)
		writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
		return
	}

	switch status {
	case "already_exists":
		writeJSON(w, http.StatusOK, map[string]any{
			"status":      "already_exists",
			"stored_path": file.StoredPath,
		})
	case "resuming":
		w.Header().Set("Upload-Offset", strconv.FormatInt(sess.Offset, 10))
		writeJSON(w, http.StatusOK, map[string]any{
			"status":    "resuming",
			"upload_id": sess.UploadID,
			"offset":    sess.Offset,
		})
	default:
		w.Header().Set("Upload-Offset", "0")
		writeJSON(w, http.StatusCreated, map[string]any{
			"status":    "created",
			"upload_id": sess.UploadID,
			"offset":    0,
		})
	}
}

func (s *Server) handleHeadUpload(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	sess, err := s.store.GetSession(id)
	if errors.Is(err, ErrNotFound) {
		w.WriteHeader(http.StatusNotFound)
		return
	}
	if err != nil {
		w.WriteHeader(http.StatusInternalServerError)
		return
	}
	w.Header().Set("Upload-Offset", strconv.FormatInt(sess.Offset, 10))
	w.Header().Set("Upload-Length", strconv.FormatInt(sess.Size, 10))
	w.WriteHeader(http.StatusOK)
}

func (s *Server) handlePatchUpload(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	offsetHeader := r.Header.Get("Upload-Offset")
	clientOffset, err := strconv.ParseInt(offsetHeader, 10, 64)
	if err != nil || clientOffset < 0 {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid or missing Upload-Offset header"})
		return
	}

	newOffset, completedFile, err := s.store.AppendChunk(id, clientOffset, r.Body)
	if err != nil {
		var mismatch *OffsetMismatchError
		switch {
		case errors.Is(err, ErrNotFound):
			writeJSON(w, http.StatusNotFound, map[string]string{"error": "upload session not found"})
		case errors.As(err, &mismatch):
			w.Header().Set("Upload-Offset", strconv.FormatInt(mismatch.Expected, 10))
			writeJSON(w, http.StatusConflict, map[string]any{
				"error":           mismatch.Error(),
				"expected_offset": mismatch.Expected,
			})
		case errors.Is(err, ErrHashMismatch):
			writeJSON(w, http.StatusUnprocessableEntity, map[string]string{"error": err.Error()})
		case errors.Is(err, ErrSizeExceeded):
			writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": err.Error()})
		default:
			log.Printf("patch upload %s error: %v", id, err)
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
		}
		return
	}

	w.Header().Set("Upload-Offset", strconv.FormatInt(newOffset, 10))
	if completedFile != nil {
		log.Printf("backed up: %s (%d bytes)", completedFile.StoredPath, completedFile.Size)
		writeJSON(w, http.StatusOK, map[string]any{
			"status":      "completed",
			"offset":      newOffset,
			"stored_path": completedFile.StoredPath,
		})
		return
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"status": "uploading",
		"offset": newOffset,
	})
}

func (s *Server) handleDeleteUpload(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	err := s.store.CancelUpload(id)
	if errors.Is(err, ErrNotFound) {
		writeJSON(w, http.StatusNotFound, map[string]string{"error": "upload session not found"})
		return
	}
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]string{"error": err.Error()})
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func parseIntQuery(r *http.Request, key string, fallback int) int {
	val := r.URL.Query().Get(key)
	if val == "" {
		return fallback
	}
	n, err := strconv.Atoi(val)
	if err != nil || n < 0 {
		return fallback
	}
	return n
}
