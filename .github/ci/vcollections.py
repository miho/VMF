"""Seed only the pinned VCollections release when the CI mirror lags Central."""
from hashlib import sha256
from pathlib import Path
from urllib.error import URLError
from urllib.request import urlopen


VERSION = "0.3.8"
FILES = {
    ".pom": "a1a7be1a4fb8ed56b1d904534f4507dc8b5ee429027e189641e091ba06327a48",
    ".module": "9e7ec4a2622cd34c14deaf1db50ca03b76d3a26025812d86f631edfed968235e",
    ".jar": "bfd78749de9b667a64d223ac912b881acb389fd8d9a8795c05851ff0ce7ac72e",
    "-sources.jar": "9ab95845355590a07f1ad5797f6b3bb84de088a3c6721979b2ab1d7c1cb9ccec",
}


def install(repository):
    prefix = f"eu/mihosoft/vcollections/vcollections/{VERSION}/vcollections-{VERSION}"
    for suffix, expected in FILES.items():
        relative = prefix + suffix
        dest = repository / relative
        if dest.is_file() and sha256(dest.read_bytes()).hexdigest() == expected:
            continue
        for host in ("maven-central.storage-download.googleapis.com", "repo.maven.apache.org", "repo1.maven.org"):
            try:
                with urlopen(f"https://{host}/maven2/{relative}", timeout=30) as response:
                    data = response.read()
            except (URLError, TimeoutError) as error:
                print(host, error)
                continue
            if sha256(data).hexdigest() != expected:
                raise ValueError(f"Checksum mismatch for {relative} from {host}")
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)
            break
        else:
            raise OSError(f"Could not download {relative}")


if __name__ == "__main__":
    install(Path.home() / ".m2/repository")
