"""Auto-recomputes team contribution percentages from ORBIT_Capstone_Project_Report.docx."""
import re
from collections import defaultdict
from pathlib import Path
import docx

DOCX_PATH = Path(__file__).parent / "ORBIT_Capstone_Project_Report.docx"
WEIGHTS = {"EXP": 3.0, "FAIL": 2.0, "DEC": 2.0, "PE": 3.0, "LOG": 1.0, "BLD": 0.5}

def main():
    doc = docx.Document(str(DOCX_PATH))
    counts = defaultdict(lambda: defaultdict(int))
    current_cat = None
    for p in doc.paragraphs:
        t = p.text.strip()
        m_id = re.match(r"^(EXP|FAIL|DEC|PE|LOG|BLD)-\d+", t)
        if m_id:
            current_cat = m_id.group(1)
        m_auth = re.match(r"^Author:\s*(.+)$", t)
        if m_auth and current_cat:
            counts[m_auth.group(1).strip()][current_cat] += 1
            current_cat = None

    totals = {}
    for author, cats in counts.items():
        totals[author] = sum(cats[c] * WEIGHTS[c] for c in WEIGHTS)
    grand = sum(totals.values()) or 1.0
    print("Author | EXP | FAIL | DEC | PE | LOG | BLD | Points | Share")
    for author, pts in sorted(totals.items(), key=lambda x: -x[1]):
        c = counts[author]
        print(f"{author} | {c['EXP']} | {c['FAIL']} | {c['DEC']} | {c['PE']} | {c['LOG']} | {c['BLD']} | {pts:.1f} | {pts/grand*100:.1f}%")

if __name__ == "__main__":
    main()
