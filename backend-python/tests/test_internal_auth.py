from fastapi.testclient import TestClient

from app.main import app
from app.config import settings


def test_internal_writes_require_configured_secret(monkeypatch):
    monkeypatch.setattr(settings, "rag_internal_token", "test-internal-secret")
    client = TestClient(app)
    assert client.post("/internal/v1/parse/markdown", json={"markdown": "# Test"}).status_code == 401
    assert client.post("/internal/v1/parse/markdown", json={"markdown": "# Test"},
                       headers={"X-Internal-Token": "wrong"}).status_code == 401
    assert client.post("/internal/v1/parse/markdown", json={"markdown": "# Test"},
                       headers={"X-Internal-Token": "test-internal-secret"}).status_code == 200
    assert client.get("/internal/v1/health").status_code == 200


def test_production_without_internal_secret_fails_closed(monkeypatch):
    monkeypatch.setattr(settings, "rag_internal_token", "")
    monkeypatch.setattr(settings, "workbench_env", "production")
    client = TestClient(app)
    assert client.post("/internal/v1/parse/markdown", json={"markdown": "# Test"}).status_code == 503
