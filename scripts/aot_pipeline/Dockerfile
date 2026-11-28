FROM python:3.11-slim

WORKDIR /workspace
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY convert_models.py .
ENTRYPOINT ["python", "convert_models.py", "--out", "/output"]
