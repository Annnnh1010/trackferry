package cache

import "syscall"

// free is the space left for us on dir's disk.
func free(dir string) (int64, error) {
	left, _, err := Space(dir)
	return left, err
}

// Space is what is left for us on dir's disk, and how big the disk is.
func Space(dir string) (left, total int64, err error) {
	var st syscall.Statfs_t
	if err := syscall.Statfs(dir, &st); err != nil {
		return 0, 0, err
	}
	return int64(st.Bavail) * int64(st.Bsize), int64(st.Blocks) * int64(st.Bsize), nil
}
