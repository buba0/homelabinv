package dev.homelabinv.desktop.components;

import java.awt.event.MouseEvent;
import javax.swing.JList;
import javax.swing.ListModel;

/** The app's list: Mac mouse rules (SPEC-MENUS 5.6). Use it instead of {@link JList}. */
public class HList<E> extends JList<E> {
  private static final long serialVersionUID = 1L;

  public HList() {
    super();
  }

  public HList(ListModel<E> model) {
    super(model);
  }

  public HList(E[] items) {
    super(items);
  }

  @Override
  protected void processMouseEvent(MouseEvent e) {
    if (!MacMouse.isMacCtrlClick(e)) {
      super.processMouseEvent(e);
      return;
    }
    int i = locationToIndex(e.getPoint());
    if (i >= 0 && !getCellBounds(i, i).contains(e.getPoint())) {
      i = -1;
    }
    MacMouse.handle(
        i, getSelectedIndices(), () -> super.processMouseEvent(e), this::setSelectedIndices);
  }
}
