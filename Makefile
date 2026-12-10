# Run from a POSIX shell: Git Bash on Windows, or WSL/Linux/macOS.
SHELL := /bin/sh

CLUSTER   ?= chivito
IMAGE_TAG ?= dev
APPS      := order-api kitchen-worker

.PHONY: help build test images

help:
	@grep -E '^[a-z-]+:.*## ' $(MAKEFILE_LIST) | awk -F':.*## ' '{printf "  %-14s %s\n", $$1, $$2}'

build: ## Compile and run the tests
	mvn -B verify

test: build

images: ## Build both images into the local Docker daemon with Jib
	mvn -B -DskipTests -Dimage.tag=$(IMAGE_TAG) package jib:dockerBuild
