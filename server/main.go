package main

import (
	"flag"
	"log"
	"net/http"
	"os"
	"time"
)

func main() {
	defaultAddr := envOrDefault("OMNIBACKUP_ADDR", ":8090")
	defaultData := envOrDefault("OMNIBACKUP_DATA_DIR", "./data")
	defaultKey := os.Getenv("OMNIBACKUP_API_KEY")

	addr := flag.String("addr", defaultAddr, "HTTP listen address (e.g. :8090)")
	dataDir := flag.String("data", defaultData, "Directory where backed up media and metadata are stored")
	apiKey := flag.String("api-key", defaultKey, "Bearer API key required for requests (recommended)")
	flag.Parse()

	store, err := NewStore(*dataDir)
	if err != nil {
		log.Fatalf("failed to initialize storage at %s: %v", *dataDir, err)
	}

	if *apiKey == "" {
		log.Println("WARNING: OMNIBACKUP_API_KEY is empty! Server is running without authentication.")
	}

	srv := NewServer(store, *apiKey)
	httpServer := &http.Server{
		Addr:              *addr,
		Handler:           srv,
		ReadHeaderTimeout: 30 * time.Second,
		IdleTimeout:       120 * time.Second,
	}

	stats := store.Stats()
	log.Printf("OmniBackup Server v%s listening on %s (data: %s, backed up files: %d)",
		ServerVersion, *addr, *dataDir, stats.TotalFiles)

	if err := httpServer.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatalf("server error: %v", err)
	}
}

func envOrDefault(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}
