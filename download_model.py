import os
import urllib.request
import zipfile

MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
TARGET_DIR = os.path.join(os.path.dirname(__file__), "app", "src", "main", "assets")
ZIP_NAME = "vosk-model-small-en-us-0.15.zip"

def download_and_extract():
    os.makedirs(TARGET_DIR, exist_ok=True)
    zip_path = os.path.join(TARGET_DIR, ZIP_NAME)
    
    print(f"[*] Dang tai mo hinh Vosk tieng Anh nhe (~40MB) tu: {MODEL_URL}")
    urllib.request.urlretrieve(MODEL_URL, zip_path)
    print("[+] Tai xong! Dang giai nen vao assets...")
    
    with zipfile.ZipFile(zip_path, 'r') as zip_ref:
        zip_ref.extractall(TARGET_DIR)
        
    if os.path.exists(zip_path):
        os.remove(zip_path)
    print("[✓] Hoan tat! Mo hinh da san sang tai app/src/main/assets/vosk-model-small-en-us-0.15")

if __name__ == "__main__":
    download_and_extract()
